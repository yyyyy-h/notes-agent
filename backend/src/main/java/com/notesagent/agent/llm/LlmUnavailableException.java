package com.notesagent.agent.llm;

/** 调用不可用（网络/鉴权/限流/超时）。上层据此走 fail-closed。 */
public class LlmUnavailableException extends RuntimeException {

    public LlmUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

    public LlmUnavailableException(String message) {
        super(message);
    }
}
