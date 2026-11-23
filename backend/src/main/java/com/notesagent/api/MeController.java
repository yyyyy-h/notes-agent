package com.notesagent.api;

import com.notesagent.auth.UserRepository;
import com.notesagent.tenant.TenantContext;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 当前身份。既是前端初始化用，也是"认证是否生效"的最小验收入口。
 */
@RestController
@RequestMapping("/api")
public class MeController {

    private final UserRepository users;

    public MeController(UserRepository users) {
        this.users = users;
    }

    @GetMapping("/me")
    public Map<String, Object> me() {
        var userId = TenantContext.require();
        var user = users.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("请先登录"));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", user.id().toString());
        body.put("username", user.username());
        body.put("status", user.status());
        return body;
    }
}
