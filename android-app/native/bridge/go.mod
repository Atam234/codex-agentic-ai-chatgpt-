module codexmobile/bridge

go 1.26.0

require github.com/openai/openai-go/v4 v4.15.0

require (
	github.com/coder/websocket v1.8.16 // indirect
	github.com/tidwall/gjson v1.21.2 // indirect
	github.com/tidwall/match v1.2.0 // indirect
	github.com/tidwall/pretty v1.3.1 // indirect
	github.com/tidwall/sjson v1.2.12 // indirect
)

// The user's fork, checked out next to this repository.
replace github.com/openai/openai-go/v4 => ../../../../openai-go-agentic-ai-chatgpt-
