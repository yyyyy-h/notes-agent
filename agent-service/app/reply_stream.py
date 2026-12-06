"""Decode the leading public reply field without exposing the rest of the model envelope."""

import json
import re
from typing import Callable

_ENVELOPE = r'\s*(?:```(?:json)?\s*)?\{\s*'
_PREFIX = re.compile(_ENVELOPE + r'"change"\s*:\s*null\s*,\s*"answer"\s*:\s*"')
_SPECIAL = re.compile(r'["\\]')


_APPROACH = re.compile(_ENVELOPE + r'"change"\s*:\s*null\s*,\s*"approach"\s*:\s*')


class ReplyStream:
    def __init__(self, emit: Callable[[str | None], None], on_stage: Callable[[str], None] | None = None):
        self.on_stage = on_stage
        self.emit = emit
        self.pending = ""
        self.started = False
        self.closed = False
        self.visible = False

    def feed(self, chunk: str) -> None:
        if self.closed:
            return
        self.pending += chunk
        if not self.started:
            intro = _APPROACH.match(self.pending)
            if intro:
                try:
                    value, end = json.JSONDecoder().raw_decode(self.pending[intro.end():])
                except ValueError:
                    self.closed = len(self.pending) > 1600
                    return
                if not isinstance(value, str) or len(value) > 180:
                    self.closed = True
                    return
                summary = " ".join(value.split())
                if summary and self.on_stage:
                    self.on_stage("approach:" + summary)
                self.pending = '{"change":null' + self.pending[intro.end() + end:]
            match = _PREFIX.match(self.pending)
            if not match:
                self.closed = len(self.pending) > 256
                return
            self.started = True
            self.pending = self.pending[match.end():]
        output = []
        while self.pending and not self.closed:
            special = _SPECIAL.search(self.pending)
            end = special.start() if special else len(self.pending)
            if end:
                output.append(self.pending[:end])
                self.pending = self.pending[end:]
                continue
            if self.pending[0] == '"':
                self.closed = True
                break
            size = 6 if self.pending.startswith("\\u") else 2
            if len(self.pending) < size:
                break
            try:
                decoded = json.loads('"' + self.pending[:size] + '"')
                if 0xD800 <= ord(decoded) <= 0xDBFF:
                    if len(self.pending) < 12:
                        break
                    size = 12
                    decoded = json.loads('"' + self.pending[:size] + '"')
                decoded.encode("utf-8")
            except (ValueError, UnicodeError):
                self.closed = True
                break
            output.append(decoded)
            self.pending = self.pending[size:]
        if output:
            self.visible = True
            self.emit("".join(output))

    def reset(self) -> None:
        if self.visible:
            self.emit(None)
