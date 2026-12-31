#!/bin/sh
# Mail's helper: answers one connection on Mail's socket (systemd starts it for each one, see
# mail-claude.socket beside this file). The prompt arrives on standard input and Claude Code's answer
# leaves on standard output. It runs the one command Mail would run itself (LabelAdvisor.command(); a
# test keeps the two the same) and takes nothing else from the caller: whoever can reach the socket can
# ask Claude a question, with no tools, and nothing more. Reading files is refused on top of that: without
# it Claude Code puts a file into the question wherever the text holds @/path, tools or not. It holds
# Docker's rights so that Mail need not.
set -eu
: "${MAIL_CLAUDE_CONTAINER:?set MAIL_CLAUDE_CONTAINER}"
exec docker exec -i ${MAIL_CLAUDE_USER:+-u "$MAIL_CLAUDE_USER"} -w /tmp ${MAIL_CLAUDE_HOME:+-e "HOME=$MAIL_CLAUDE_HOME"} \
    -e DISABLE_AUTOUPDATER=1 -e CLAUDE_CODE_DISABLE_CLAUDE_MDS=1 -e CLAUDE_CODE_DISABLE_AUTO_MEMORY=1 \
    "$MAIL_CLAUDE_CONTAINER" "${MAIL_CLAUDE_BINARY:-claude}" -p --no-session-persistence --tools "" \
    --setting-sources "" --strict-mcp-config --settings '{"permissions":{"deny":["Read"]}}' \
    --model "${MAIL_CLAUDE_MODEL:-opus}" \
    --system-prompt "You file email senders into a person's Gmail labels. Answer with JSON only." \
    --output-format json
