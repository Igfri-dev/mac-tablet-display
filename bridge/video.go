package main

import (
	"sync"
)

const frameHistory = 8

type frameStore struct {
	mu     sync.Mutex
	frames [frameHistory][]byte
	tail   uint64
	update chan struct{}
}

func newFrameStore() *frameStore {
	return &frameStore{update: make(chan struct{})}
}

func (f *frameStore) publish(frame []byte) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.tail++
	f.frames[f.tail%frameHistory] = frame
	close(f.update)
	f.update = make(chan struct{})
}

func (f *frameStore) after(sequence uint64) (frame []byte, next uint64, update <-chan struct{}) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.tail-sequence > frameHistory {
		return nil, f.tail, f.update
	}
	if sequence == f.tail {
		return nil, sequence, f.update
	}
	next = sequence + 1
	return f.frames[next%frameHistory], next, f.update
}

func (f *frameStore) cursor() uint64 {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.tail
}
