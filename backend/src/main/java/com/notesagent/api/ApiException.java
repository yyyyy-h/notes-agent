package com.notesagent.api;

/**
 * 业务异常：携带稳定的错误码与 HTTP 状态。
 *
 * <p>错误码是契约的一部分——前端与测试都依赖它，不要随手改字符串。
 */
public class ApiException extends RuntimeException {

    private final int status;
    private final String code;

    public ApiException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static ApiException unauthorized(String message) {
        return new ApiException(401, "AUTH_REQUIRED", message);
    }

    public static ApiException invalidCredentials() {
        // 故意不区分"用户不存在"与"密码错误"，避免账号枚举
        return new ApiException(401, "INVALID_CREDENTIALS", "用户名或密码错误");
    }

    public static ApiException badRequest(String code, String message) {
        return new ApiException(400, code, message);
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(409, code, message);
    }
}
