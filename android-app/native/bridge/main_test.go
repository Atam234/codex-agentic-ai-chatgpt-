package main

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func call(t *testing.T, handler http.HandlerFunc, req string) ([]event, error) {
	t.Helper()
	srv := httptest.NewServer(handler)
	defer srv.Close()
	t.Setenv("OPENAI_BASE_URL", srv.URL+"/v1")
	t.Setenv("OPENAI_API_KEY", "test-key")
	var buf bytes.Buffer
	err := run(context.Background(), strings.NewReader(req), emitter{json.NewEncoder(&buf)})
	var events []event
	for dec := json.NewDecoder(&buf); ; {
		var ev event
		if e := dec.Decode(&ev); e == io.EOF {
			return events, err
		} else if e != nil {
			t.Fatal(e)
		}
		events = append(events, ev)
	}
}

func sse(lines ...string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/event-stream")
		for _, l := range lines {
			io.WriteString(w, "data: "+l+"\n\n")
		}
		io.WriteString(w, "data: [DONE]\n\n")
	}
}

const chatReq = `{"op":"chat","body":{"model":"m","messages":[{"role":"system","content":"s"},{"role":"user","content":"hi"},
 {"role":"assistant","tool_calls":[{"id":"a","type":"function","function":{"name":"f","arguments":"{}"}}]},
 {"role":"tool","tool_call_id":"a","content":"ok"}],
 "tools":[{"type":"function","function":{"name":"f","parameters":{"type":"object"}}}]}}`

func TestChatStreamsTextAndTools(t *testing.T) {
	var sent map[string]any
	stream := sse(
		`{"choices":[{"index":0,"delta":{"reasoning_content":"hmm"}}]}`,
		`{"choices":[{"index":0,"delta":{"content":"Kumusta"}}]}`,
		`{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"read_file","arguments":"{\"pa"}}]}}]}`,
		`{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"th\":\"a\"}"}}]},"finish_reason":"tool_calls"}]}`,
		`{"choices":[],"usage":{"prompt_tokens":9,"completion_tokens":7}}`)
	events, err := call(t, func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer test-key" || r.URL.Path != "/v1/chat/completions" {
			t.Errorf("bad request: %s %v", r.URL.Path, r.Header)
		}
		json.NewDecoder(r.Body).Decode(&sent)
		stream(w, r)
	}, chatReq)
	if err != nil {
		t.Fatal(err)
	}
	if msgs := sent["messages"].([]any); len(msgs) != 4 || msgs[3].(map[string]any)["tool_call_id"] != "a" || len(sent["tools"].([]any)) != 1 {
		t.Fatalf("messages not forwarded: %v", sent)
	}
	got, _ := json.Marshal(events)
	want := `[{"t":"think","v":"hmm"},{"t":"delta","v":"Kumusta"},{"t":"tool","v":"{\"path\":\"a\"}","id":"c1","name":"read_file"},{"t":"done","v":"tool_calls","tokens":7,"prompt":9}]`
	if string(got) != want {
		t.Fatalf("got  %s\nwant %s", got, want)
	}
}

func TestSignatureGoesBothWays(t *testing.T) {
	var body []byte
	stream := sse(`{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"c","extra_content":{"google":{"thought_signature":"out"}},"function":{"name":"f","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}`)
	events, err := call(t, func(w http.ResponseWriter, r *http.Request) {
		body, _ = io.ReadAll(r.Body)
		stream(w, r)
	}, strings.Replace(chatReq, `"id":"a",`, `"id":"a","extra_content":{"google":{"thought_signature":"in"}},`, 1))
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(body), `"thought_signature":"in"`) {
		t.Fatalf("signature not sent: %s", body)
	}
	if string(events[0].Extra) != `{"google":{"thought_signature":"out"}}` {
		t.Fatalf("signature not received: %+v", events[0])
	}
}

func TestAPIErrorIsReadable(t *testing.T) {
	_, err := call(t, func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(401)
		io.WriteString(w, `{"error":{"message":"Incorrect API key","type":"x"}}`)
	}, chatReq)
	if err == nil || describe(err) != "HTTP 401: Incorrect API key" {
		t.Fatalf("got %v", err)
	}
}

func TestErrorsOfOtherProvidersAreReadable(t *testing.T) {
	for _, body := range []string{`{"error":"Out of credits"}`, `[{"error":{"code":429,"message":"Out of credits"}}]`, `{"message":"Out of credits"}`} {
		_, err := call(t, func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(402)
			io.WriteString(w, body)
		}, chatReq)
		if err == nil || describe(err) != "HTTP 402: Out of credits" {
			t.Errorf("%s: got %v", body, err)
		}
	}
}

func TestModelsImageSpeechTranscribe(t *testing.T) {
	dir := t.TempDir()
	audio := filepath.Join(dir, "in.m4a")
	os.WriteFile(audio, []byte("sound"), 0o600)
	h := func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		switch r.URL.Path {
		case "/v1/models":
			io.WriteString(w, `{"object":"list","data":[{"id":"a"},{"id":"b"}]}`)
		case "/v1/images/generations":
			io.WriteString(w, `{"data":[{"b64_json":"aW1n"}]}`)
		case "/v1/audio/speech":
			w.Header().Set("Content-Type", "audio/mpeg")
			io.WriteString(w, "mp3")
		case "/v1/audio/transcriptions":
			io.WriteString(w, `{"text":"kumusta"}`)
		}
	}
	if ev, err := call(t, h, `{"op":"models"}`); err != nil || strings.Join(ev[0].List, ",") != "a,b" {
		t.Fatal(ev, err)
	}
	for op, want := range map[string]string{"image": "img", "speech": "mp3"} {
		out := filepath.Join(dir, op)
		body, _ := json.Marshal(map[string]any{"op": op, "output": out, "body": map[string]any{"model": "m", "prompt": "p", "input": "x", "voice": "alloy"}})
		if _, err := call(t, h, string(body)); err != nil {
			t.Fatal(op, err)
		}
		if b, _ := os.ReadFile(out); string(b) != want {
			t.Fatalf("%s wrote %q", op, b)
		}
	}
	if ev, err := call(t, h, `{"op":"transcribe","file":"`+audio+`","body":{"model":"m"}}`); err != nil || ev[0].Value != "kumusta" {
		t.Fatal(ev, err)
	}
}

func TestBaseURLPolicy(t *testing.T) {
	for base, ok := range map[string]bool{
		"": true, "https://api.openai.com/v1": true, "http://127.0.0.1:8080/v1": true,
		"http://192.168.1.5:11434/v1": true, "http://example.com/v1": false, "http://8.8.8.8/v1": false,
		"ftp://10.0.0.1": false, "nonsense": false,
	} {
		if err := checkBaseURL(base); (err == nil) != ok {
			t.Errorf("%q: %v", base, err)
		}
	}
}
