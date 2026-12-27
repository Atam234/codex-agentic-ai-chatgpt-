// Command bridge is the AI client of the Android app, built on openai-go.
//
// The app starts one process per request and writes one JSON request to stdin.
// Events come back on stdout, one JSON object per line. The same client serves
// the OpenAI API, any OpenAI-compatible server, and the on-device llama-server;
// only OPENAI_BASE_URL and OPENAI_API_KEY differ. Killing the process cancels
// the request.
package main

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"strings"

	"github.com/openai/openai-go/v4"
	"github.com/openai/openai-go/v4/option"
)

type request struct {
	Op     string          `json:"op"`
	Body   json.RawMessage `json:"body"`
	File   string          `json:"file"`   // input file (transcribe)
	Output string          `json:"output"` // output file (image, speech)
}

type event struct {
	Type   string          `json:"t"`
	Value  string          `json:"v,omitempty"`
	ID     string          `json:"id,omitempty"`
	Name   string          `json:"name,omitempty"`
	Tokens int64           `json:"tokens,omitempty"`
	Prompt int64           `json:"prompt,omitempty"`
	List   []string        `json:"list,omitempty"`
	Extra  json.RawMessage `json:"extra,omitempty"`
}

type emitter struct{ enc *json.Encoder }

func (e emitter) send(ev event) { _ = e.enc.Encode(ev) }

func main() {
	out := emitter{json.NewEncoder(os.Stdout)}
	if err := run(context.Background(), os.Stdin, out); err != nil {
		out.send(event{Type: "error", Value: describe(err)})
		os.Exit(1)
	}
}

func run(ctx context.Context, in io.Reader, out emitter) error {
	var req request
	if err := json.NewDecoder(in).Decode(&req); err != nil {
		return fmt.Errorf("bad request: %w", err)
	}
	base := os.Getenv("OPENAI_BASE_URL")
	if err := checkBaseURL(base); err != nil {
		return err
	}
	opts := []option.RequestOption{option.WithMaxRetries(2), option.WithMiddleware(plainErrors)}
	if os.Getenv("OPENAI_API_KEY") == "" {
		opts = append(opts, option.WithHeaderDel("authorization")) // LAN servers without auth
	}
	if strings.HasPrefix(base, "http://") {
		// openai-go still sends a key over HTTP to loopback only (llama-server).
		// No retries: a slow phone would only start the same long prompt again.
		opts = append(opts, option.WithUnsafeAllowHTTP(), option.WithMaxRetries(0))
	}
	client := openai.NewClient(opts...)

	switch req.Op {
	case "chat":
		return chat(ctx, client, req, out)
	case "models":
		var ids []string
		pager := client.Models.ListAutoPaging(ctx)
		for pager.Next() {
			ids = append(ids, pager.Current().ID)
		}
		if err := pager.Err(); err != nil {
			return err
		}
		out.send(event{Type: "done", List: ids})
		return nil
	case "image":
		return image(ctx, client, req, out)
	case "speech":
		return speech(ctx, client, req, out)
	case "transcribe":
		return transcribe(ctx, client, req, out)
	}
	return fmt.Errorf("unknown op %q", req.Op)
}

// plainErrors rewrites error replies to the shape OpenAI uses, which is the only one openai-go reads.
// Hugging Face sends {"error":"text"} and Gemini sends a list with one error.
func plainErrors(r *http.Request, next option.MiddlewareNext) (*http.Response, error) {
	res, err := next(r)
	if err != nil || res.StatusCode < 400 {
		return res, err
	}
	body, _ := io.ReadAll(io.LimitReader(res.Body, 1<<20))
	res.Body.Close()
	var list []json.RawMessage
	if json.Unmarshal(body, &list) == nil && len(list) > 0 {
		body = list[0]
	}
	var text struct{ Error, Message string }
	if json.Unmarshal(body, &text) == nil && text.Error+text.Message != "" {
		if text.Error == "" {
			text.Error = text.Message
		}
		body, _ = json.Marshal(map[string]any{"error": map[string]string{"message": text.Error}})
	}
	res.Body = io.NopCloser(bytes.NewReader(body))
	res.ContentLength = int64(len(body))
	return res, nil
}

// checkBaseURL refuses to send an API key in clear text over the internet.
// Plain HTTP stays available for this phone and for private LAN addresses.
func checkBaseURL(base string) error {
	if base == "" {
		return nil
	}
	u, err := url.Parse(base)
	if err != nil || u.Host == "" {
		return errors.New("invalid base URL")
	}
	if u.Scheme == "https" || (u.Scheme == "http" && isPrivateHost(u.Hostname())) {
		return nil
	}
	return errors.New("the base URL must use https:// (http:// is only allowed for LAN addresses)")
}

func chat(ctx context.Context, client openai.Client, req request, out emitter) error {
	var params openai.ChatCompletionNewParams
	if err := json.Unmarshal(req.Body, &params); err != nil {
		return fmt.Errorf("bad chat body: %w", err)
	}
	type call struct {
		id, name, args string
		extra          json.RawMessage
	}
	var calls []call
	var finish string
	var tokens, prompt int64

	// openai-go drops fields it does not know, so the signatures are put back into the finished request.
	var raw struct {
		Messages []struct {
			ToolCalls []struct {
				Extra json.RawMessage `json:"extra_content"`
			} `json:"tool_calls"`
		} `json:"messages"`
	}
	if err := json.Unmarshal(req.Body, &raw); err != nil {
		return fmt.Errorf("bad chat body: %w", err)
	}
	var opts []option.RequestOption
	for i, m := range raw.Messages {
		for j, c := range m.ToolCalls {
			if c.Extra != nil {
				opts = append(opts, option.WithJSONSet(fmt.Sprintf("messages.%d.tool_calls.%d.extra_content", i, j), c.Extra))
			}
		}
	}
	stream := client.Chat.Completions.NewStreaming(ctx, params, opts...)
	defer stream.Close()
	for stream.Next() {
		chunk := stream.Current()
		if chunk.Usage.CompletionTokens > 0 {
			tokens, prompt = chunk.Usage.CompletionTokens, chunk.Usage.PromptTokens
		}
		if len(chunk.Choices) == 0 {
			continue
		}
		choice := chunk.Choices[0]
		if choice.FinishReason != "" {
			finish = string(choice.FinishReason)
		}
		// Extension used by llama-server and other compatible servers.
		if field, ok := choice.Delta.JSON.ExtraFields["reasoning_content"]; ok {
			var text string
			if json.Unmarshal([]byte(field.Raw()), &text) == nil && text != "" {
				out.send(event{Type: "think", Value: text})
			}
		}
		if text := choice.Delta.Content + choice.Delta.Refusal; text != "" {
			out.send(event{Type: "delta", Value: text})
		}
		for _, tc := range choice.Delta.ToolCalls {
			i := int(tc.Index)
			if i < 0 || i > 31 {
				return errors.New("server sent an invalid tool call")
			}
			for len(calls) <= i {
				calls = append(calls, call{})
			}
			if tc.ID != "" {
				calls[i].id = tc.ID
			}
			// Gemini signs its calls and rejects the next request if the signature is missing.
			if field, ok := tc.JSON.ExtraFields["extra_content"]; ok {
				calls[i].extra = json.RawMessage(field.Raw())
			}
			calls[i].name += tc.Function.Name
			calls[i].args += tc.Function.Arguments
		}
	}
	if err := stream.Err(); err != nil {
		return err
	}
	for i, c := range calls {
		if c.id == "" {
			c.id = fmt.Sprintf("call_%d", i)
		}
		out.send(event{Type: "tool", ID: c.id, Name: c.name, Value: c.args, Extra: c.extra})
	}
	out.send(event{Type: "done", Value: finish, Tokens: tokens, Prompt: prompt})
	return nil
}

func image(ctx context.Context, client openai.Client, req request, out emitter) error {
	var params openai.ImageGenerateParams
	if err := json.Unmarshal(req.Body, &params); err != nil {
		return err
	}
	res, err := client.Images.Generate(ctx, params)
	if err != nil {
		return err
	}
	if len(res.Data) == 0 || res.Data[0].B64JSON == "" {
		return errors.New("the server returned no image data")
	}
	data, err := base64.StdEncoding.DecodeString(res.Data[0].B64JSON)
	if err != nil {
		return err
	}
	if err := os.WriteFile(req.Output, data, 0o600); err != nil {
		return err
	}
	out.send(event{Type: "done", Value: req.Output})
	return nil
}

func speech(ctx context.Context, client openai.Client, req request, out emitter) error {
	var params openai.AudioSpeechNewParams
	if err := json.Unmarshal(req.Body, &params); err != nil {
		return err
	}
	res, err := client.Audio.Speech.New(ctx, params)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	f, err := os.OpenFile(req.Output, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
	if err != nil {
		return err
	}
	_, err = io.Copy(f, res.Body)
	if err = errors.Join(err, f.Close()); err != nil {
		return err
	}
	out.send(event{Type: "done", Value: req.Output})
	return nil
}

func transcribe(ctx context.Context, client openai.Client, req request, out emitter) error {
	var body struct {
		Model string `json:"model"`
	}
	if err := json.Unmarshal(req.Body, &body); err != nil {
		return err
	}
	f, err := os.Open(req.File)
	if err != nil {
		return err
	}
	defer f.Close()
	res, err := client.Audio.Transcriptions.New(ctx, openai.AudioTranscriptionNewParams{
		Model: body.Model,
		File:  f,
	})
	if err != nil {
		return err
	}
	out.send(event{Type: "done", Value: res.Text})
	return nil
}

func describe(err error) string {
	var api *openai.Error
	if errors.As(err, &api) {
		msg := strings.TrimSpace(api.Message)
		if msg == "" {
			msg = "request failed"
		}
		return fmt.Sprintf("HTTP %d: %s", api.StatusCode, msg)
	}
	return err.Error()
}
