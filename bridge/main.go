package main

import (
	"bufio"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"flag"
	"io"
	"log"
	"math"
	"math/big"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"time"
)

const (
	maxFrame    = 8 << 20
	videoMagic  = 0x4d544431
	videoWindow = 4
)

type identity struct {
	DER   []byte
	Key   []byte
	Token [16]byte
}

func loadIdentity(path string) (identity, error) {
	if path != "" {
		data, err := os.ReadFile(path)
		if err == nil {
			var stored identity
			err = json.Unmarshal(data, &stored)
			return stored, err
		}
		if !errors.Is(err, os.ErrNotExist) {
			return identity{}, err
		}
	}
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return identity{}, err
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
	if err != nil {
		return identity{}, err
	}
	now := time.Now()
	template := x509.Certificate{
		SerialNumber: serial, Subject: pkix.Name{CommonName: "Mac Tablet Display"},
		NotBefore: now.Add(-24 * time.Hour), NotAfter: now.AddDate(10, 0, 0),
		KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}
	var result identity
	result.DER, err = x509.CreateCertificate(rand.Reader, &template, &template, &key.PublicKey, key)
	if err != nil {
		return identity{}, err
	}
	result.Key, err = x509.MarshalPKCS8PrivateKey(key)
	if err != nil {
		return identity{}, err
	}
	if _, err := rand.Read(result.Token[:]); err != nil {
		return identity{}, err
	}
	if path != "" {
		if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
			return identity{}, err
		}
		file, err := os.CreateTemp(filepath.Dir(path), ".identity-*")
		if err != nil {
			return identity{}, err
		}
		defer os.Remove(file.Name())
		writeErr := json.NewEncoder(file).Encode(result)
		closeErr := file.Close()
		if err := errors.Join(writeErr, closeErr); err != nil {
			return identity{}, err
		}
		if err := os.Link(file.Name(), path); err != nil {
			if errors.Is(err, os.ErrExist) {
				return loadIdentity(path)
			}
			return identity{}, err
		}
	}
	return result, nil
}

func (id identity) code() string {
	digest := sha256.Sum256(id.DER)
	var payload [32]byte
	copy(payload[:16], digest[:16])
	copy(payload[16:], id.Token[:])
	return base64.RawURLEncoding.EncodeToString(payload[:])
}

func (id identity) config() (*tls.Config, error) {
	key, err := x509.ParsePKCS8PrivateKey(id.Key)
	if err != nil {
		return nil, err
	}
	return &tls.Config{
		MinVersion:             tls.VersionTLS13,
		Certificates:           []tls.Certificate{{Certificate: [][]byte{id.DER}, PrivateKey: key}},
		SessionTicketsDisabled: true,
	}, nil
}

type input struct {
	Type     string  `json:"type"`
	Action   string  `json:"action,omitempty"`
	X        float64 `json:"x"`
	Y        float64 `json:"y"`
	Button   int     `json:"button,omitempty"`
	Pressure float64 `json:"pressure,omitempty"`
	DX       float64 `json:"dx,omitempty"`
	DY       float64 `json:"dy,omitempty"`
	Key      int     `json:"key"`
	Mods     int     `json:"mods,omitempty"`
}

func (i input) valid() bool {
	switch i.Type {
	case "pointer":
		return (i.Action == "move" || i.Action == "down" || i.Action == "up") &&
			i.X >= 0 && i.X <= 1 && i.Y >= 0 && i.Y <= 1 && i.Button >= 0 && i.Button <= 1 &&
			i.Pressure >= 0 && i.Pressure <= 1
	case "scroll":
		return math.Abs(i.DX) <= 1200 && math.Abs(i.DY) <= 1200
	case "key":
		return (i.Action == "down" || i.Action == "up") && i.Key >= 0 && i.Key <= 127 && i.Mods >= 0 && i.Mods <= 15
	case "reset":
		return true
	default:
		return false
	}
}

type server struct {
	id     identity
	frames *frameStore
	audio  *frameStore
	active chan struct{}
	input  func(input)
	width  uint16
	height uint16
}

func writeFrame(out io.Writer, frame []byte) error {
	var prefix [4]byte
	binary.BigEndian.PutUint32(prefix[:], uint32(len(frame)))
	if _, err := out.Write(prefix[:]); err != nil {
		return err
	}
	if len(frame) == 0 {
		return nil
	}
	_, err := out.Write(frame)
	return err
}

func readFrame(in io.Reader) ([]byte, error) {
	var size uint32
	if err := binary.Read(in, binary.BigEndian, &size); err != nil {
		return nil, err
	}
	if size > maxFrame {
		return nil, errors.New("frame exceeds limit")
	}
	frame := make([]byte, size)
	_, err := io.ReadFull(in, frame)
	return frame, err
}

func (s *server) serveClient(conn net.Conn) {
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(5 * time.Second))
	var provided [16]byte
	if _, err := io.ReadFull(conn, provided[:]); err != nil {
		return
	}
	if subtle.ConstantTimeCompare(provided[:], s.id.Token[:]) != 1 {
		conn.Write([]byte{1})
		return
	}
	select {
	case s.active <- struct{}{}:
	default:
		conn.Write([]byte{2})
		return
	}
	defer func() {
		s.input(input{Type: "reset"})
		s.input(input{Type: "video_idle"})
		<-s.active
	}()
	var header [9]byte
	binary.BigEndian.PutUint32(header[1:5], videoMagic)
	binary.BigEndian.PutUint16(header[5:7], s.width)
	binary.BigEndian.PutUint16(header[7:9], s.height)
	if _, err := conn.Write(header[:]); err != nil {
		return
	}
	conn.SetDeadline(time.Time{})

	done := make(chan struct{})
	ack := make(chan struct{}, videoWindow)
	enableAudio := make(chan struct{}, 1)
	go s.receiveInput(conn, ack, enableAudio, done)
	defer func() {
		conn.Close()
		<-done
	}()
	s.streamMedia(conn, ack, enableAudio, done)
}

func (s *server) receiveInput(conn net.Conn, ack chan<- struct{}, enableAudio chan<- struct{}, done chan<- struct{}) {
	defer close(done)
	defer conn.Close()
	reader := bufio.NewScanner(conn)
	reader.Buffer(make([]byte, 1024), 4096)
	for reader.Scan() {
		var event input
		if err := json.Unmarshal(reader.Bytes(), &event); err != nil {
			continue
		}
		if event.Type == "video_ack" {
			select {
			case ack <- struct{}{}:
			default:
			}
		} else if event.Type == "audio_enable" {
			select {
			case enableAudio <- struct{}{}:
			default:
			}
		} else if event.valid() {
			s.input(event)
		}
	}
}

func (s *server) streamMedia(conn net.Conn, ack <-chan struct{}, enableAudio <-chan struct{}, done <-chan struct{}) {
	out := bufio.NewWriterSize(conn, 32*1024)
	send := func(frame []byte) error {
		conn.SetWriteDeadline(time.Now().Add(5 * time.Second))
		if err := writeFrame(out, frame); err != nil {
			return err
		}
		return out.Flush()
	}
	sequence := s.frames.cursor()
	waitingForKey := true
	s.input(input{Type: "keyframe"})
	inFlight := 0
	audioActive := false
	var audioSequence uint64
	startAudio := func() {
		if !audioActive {
			audioActive = true
			audioSequence = s.audio.cursor()
			s.input(input{Type: "audio_start"})
		}
	}
	defer func() {
		if audioActive {
			s.input(input{Type: "audio_stop"})
		}
	}()
	lastAck := time.Now()
	tick := time.NewTicker(2 * time.Second)
	defer tick.Stop()

	for {
		select {
		case <-done:
			return
		case <-enableAudio:
			startAudio()
		case <-ack:
			if inFlight > 0 {
				inFlight--
				lastAck = time.Now()
			}
		default:
		}
		var audioUpdate <-chan struct{}
		audioPending := false
		if audioActive {
			packet, next, changed := s.audio.after(audioSequence)
			audioSequence = next
			audioUpdate = changed
			if packet != nil {
				if send(packet) != nil {
					return
				}
				audioUpdate = nil
				audioPending = true
			}
		}
		var update <-chan struct{}
		if inFlight < videoWindow {
			frame, next, changed := s.frames.after(sequence)
			update = changed
			if frame != nil {
				sequence = next
				if waitingForKey && frame[0] != 1 {
					continue
				}
				waitingForKey = false
				if inFlight == 0 {
					lastAck = time.Now()
				}
				if err := send(frame); err != nil {
					return
				}
				inFlight++
				continue
			}
			if next != sequence {
				// References fell out of the window. Resume with a new IDR, never a stale queue.
				sequence = next
				waitingForKey = true
				s.input(input{Type: "keyframe"})
			}
		}
		if audioPending {
			continue
		}
		select {
		case <-done:
			return
		case <-enableAudio:
			startAudio()
		case <-ack:
			if inFlight > 0 {
				inFlight--
				lastAck = time.Now()
			}
		case <-update:
		case <-audioUpdate:
		case <-tick.C:
			if (inFlight > 0 && time.Since(lastAck) > 5*time.Second) || send(nil) != nil {
				return
			}
			if waitingForKey {
				s.input(input{Type: "keyframe"})
			}
		}
	}
}

func validAudio(frame []byte) bool {
	if len(frame) < 9 || len(frame) > 8197 || frame[0] != 2 || (len(frame)-5)%4 != 0 {
		return false
	}
	rate := binary.BigEndian.Uint32(frame[1:5])
	return rate >= 8000 && rate <= 192000
}

func main() {
	bind := flag.String("bind", "127.0.0.1:47774", "TCP listener")
	path := flag.String("identity", "", "private identity file")
	width := flag.Uint("width", 1920, "video width")
	height := flag.Uint("height", 1200, "video height")
	flag.Parse()
	if *width < 2 || *width > 2960 || *height < 2 || *height > 2960 {
		log.Fatal("invalid video size")
	}

	id, err := loadIdentity(*path)
	if err != nil {
		log.Fatal(err)
	}
	config, err := id.config()
	if err != nil {
		log.Fatal(err)
	}
	listener, err := tls.Listen("tcp", *bind, config)
	if err != nil {
		log.Fatal(err)
	}
	defer listener.Close()
	port := listener.Addr().(*net.TCPAddr).Port
	output := json.NewEncoder(os.Stdout)
	if err := output.Encode(map[string]string{"type": "ready", "code": id.code(), "port": strconv.Itoa(port)}); err != nil {
		log.Fatal(err)
	}
	store := newFrameStore()
	audio := newFrameStore()
	go func() {
		in := bufio.NewReader(os.Stdin)
		for {
			frame, err := readFrame(in)
			if err != nil {
				if errors.Is(err, io.EOF) {
					os.Exit(0)
				}
				log.Fatal(err)
			}
			if len(frame) > 1 && frame[0] <= 1 {
				store.publish(frame)
			} else if validAudio(frame) {
				audio.publish(frame)
			}
		}
	}()
	s := server{id: id, frames: store, audio: audio, active: make(chan struct{}, 1), width: uint16(*width), height: uint16(*height), input: func(event input) {
		if err := output.Encode(event); err != nil {
			log.Fatal(err)
		}
	}}
	pending := make(chan struct{}, 24)
	for {
		conn, err := listener.Accept()
		if err != nil {
			log.Fatal(err)
		}
		select {
		case pending <- struct{}{}:
			go func() {
				defer func() { <-pending }()
				s.serveClient(conn)
			}()
		default:
			conn.Close()
		}
	}
}
