#!/bin/zsh

# Read the provider key without echoing it or storing it in this file.
read -s "OPENAI_API_KEY?OpenAI API key: "
echo
export OPENAI_API_KEY

[[ -n "$OPENAI_API_KEY" ]] && echo "key configured" || echo "key missing"

export OPENAI_PROFILE_MODEL="${OPENAI_PROFILE_MODEL:-gpt-5.6-luna}"
export PORT="${PORT:-8787}"
python3 tools/ai-proxy/server.py
