package main

import (
	"bytes"
	"crypto/sha256"
	"crypto/tls"
	"encoding/binary"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestEncryptedSession(t *testing.T) {
	id, err := loadIdentity("")
	if err != nil {
		t.Fatal(err)
	}
	config, err := id.config()
	if err != nil {
		t.Fatal(err)
	}
	listener, err := tls.Listen("tcp", "127.0.0.1:0", config)
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	events := make(chan input, 10)
	store := newFrameStore()
	s := server{id: id, frames: store, audio: newFrameStore(), width: 1920, height: 1200, active: make(chan struct{}, 1), input: func(e input) { events <- e }}
	go func() {
		for {
			conn, err := listener.Accept()
			if err != nil {
				return
			}
			go s.serveClient(conn)
		}
	}()
	pin := sha256.Sum256(id.DER)
	dial := func(token [16]byte, expected byte) net.Conn {
		t.Helper()
		client := &tls.Config{
			MinVersion: tls.VersionTLS13, InsecureSkipVerify: true, // A private certificate is pinned below.
			VerifyConnection: func(state tls.ConnectionState) error {
				if len(state.PeerCertificates) != 1 || sha256.Sum256(state.PeerCertificates[0].Raw) != pin {
					return fmt.Errorf("unexpected certificate")
				}
				return nil
			},
		}
		conn, err := tls.DialWithDialer(&net.Dialer{Timeout: 3 * time.Second}, "tcp", listener.Addr().String(), client)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { conn.Close() })
		conn.SetDeadline(time.Now().Add(6 * time.Second))
		if _, err := conn.Write(token[:]); err != nil {
			t.Fatal(err)
		}
		var status [1]byte
		if _, err := io.ReadFull(conn, status[:]); err != nil || status[0] != expected {
			t.Fatalf("status = %v, err = %v, want %d", status, err, expected)
		}
		return conn
	}
	wrong := id.Token
	wrong[0] ^= 1
	dial(wrong, 1).Close()
	viewer := dial(id.Token, 0)
	dial(id.Token, 2).Close()

	check := func(want string) input {
		t.Helper()
		select {
		case e := <-events:
			if e.Type != want {
				t.Fatalf("event: got %v, want %s", e, want)
			}
			return e
		case <-time.After(3 * time.Second):
			t.Fatalf("timeout waiting for %s", want)
			return input{}
		}
	}
	var header [8]byte
	if _, err := io.ReadFull(viewer, header[:]); err != nil ||
		binary.BigEndian.Uint32(header[:4]) != videoMagic ||
		binary.BigEndian.Uint16(header[4:6]) != 1920 ||
		binary.BigEndian.Uint16(header[6:]) != 1200 {
		t.Fatalf("video header = %v, err = %v", header, err)
	}
	check("keyframe")
	store.publish([]byte{0, 13}) // A client joining mid-stream must receive an IDR first.
	frame := []byte{1, 72, 120}
	store.publish(frame)
	got, err := readFrame(viewer)
	if err != nil || !bytes.Equal(got, frame) {
		t.Fatalf("frame = %v, err = %v", got, err)
	}
	if _, err := io.WriteString(viewer, "{\"type\":\"video_ack\"}\n"); err != nil {
		t.Fatal(err)
	}
	if _, err := io.WriteString(viewer, "{\"type\":\"audio_enable\"}\n"); err != nil {
		t.Fatal(err)
	}
	check("audio_start")
	pcm := []byte{2, 0, 0, 187, 128, 12, 0, 26, 0}
	s.audio.publish(pcm)
	got, err = readFrame(viewer)
	if err != nil || !bytes.Equal(got, pcm) {
		t.Fatalf("audio = %v, err = %v", got, err)
	}
	heartbeat, err := readFrame(viewer)
	if err != nil || len(heartbeat) != 0 {
		t.Fatalf("heartbeat = %v, err = %v", heartbeat, err)
	}

	_, err = io.WriteString(viewer, "{\"type\":\"pointer\",\"x\":999}\n{\"type\":\"key\",\"action\":\"down\",\"key\":0,\"mods\":8}\n")
	if err != nil {
		t.Fatal(err)
	}
	if e := check("key"); e.Key != 0 || e.Mods != 8 {
		t.Fatalf("key event = %v", e)
	}
	viewer.Close()
	check("audio_stop")
	check("reset")
	check("video_idle")
}

func TestPersistentPairing(t *testing.T) {
	path := filepath.Join(t.TempDir(), "secret", "identity.json")
	first, err := loadIdentity(path)
	if err != nil {
		t.Fatal(err)
	}
	second, err := loadIdentity(path)
	if err != nil {
		t.Fatal(err)
	}
	if len(first.code()) != 43 || first.code() != second.code() {
		t.Fatal("pairing must be persistent")
	}
	info, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm() != 0600 {
		t.Fatalf("unexpected file permissions: %v", info.Mode().Perm())
	}
}

func TestFrameLimit(t *testing.T) {
	var header [4]byte
	binary.BigEndian.PutUint32(header[:], maxFrame+1)
	if _, err := readFrame(bytes.NewReader(header[:])); err == nil || !strings.Contains(err.Error(), "limit") {
		t.Fatalf("expected frame limit error, got %v", err)
	}
}

func TestFrameStoreSignalsOverrun(t *testing.T) {
	store := newFrameStore()
	start := store.cursor()
	for i := 0; i < frameHistory+2; i++ {
		store.publish([]byte{0, byte(i)})
	}
	frame, next, _ := store.after(start)
	if frame != nil || next != frameHistory+2 {
		t.Fatalf("overrun = %v, cursor = %d", frame, next)
	}
	store.publish([]byte{1, 42})
	frame, _, _ = store.after(next)
	if !bytes.Equal(frame, []byte{1, 42}) {
		t.Fatalf("resync frame = %v", frame)
	}
}

func TestAudioPacketValidation(t *testing.T) {
	good := []byte{2, 0, 0, 187, 128, 0, 0, 0, 0}
	if !validAudio(good) {
		t.Fatal("48 kHz stereo PCM was rejected")
	}
	if validAudio(good[:len(good)-2]) {
		t.Fatal("partial stereo frame was accepted")
	}
	binary.BigEndian.PutUint32(good[1:5], 999)
	if validAudio(good) {
		t.Fatal("invalid rate was accepted")
	}
}
