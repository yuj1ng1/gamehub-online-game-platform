package com.juwan.platform.foundation.auth;

import com.juwan.platform.common.config.SecurityProperties;
import com.juwan.platform.common.exception.GlobalExceptionHandler;
import com.juwan.platform.common.filter.ClientAddress;
import com.juwan.platform.common.util.TokenSigner.Role;
import com.juwan.platform.foundation.session.SessionService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TokenAuthInterceptorTest {

    @Test
    void 游客访问本人资料在进入控制器前返回2004() throws Exception {
        AuthService auth = mock(AuthService.class);
        when(auth.authenticate("test-guest-token")).thenReturn(new ActorPrincipal(
                "G_000000000001",
                null,
                Role.GUEST,
                "tk_guest",
                Long.MAX_VALUE,
                "测试游客",
                "avatar_01",
                null
        ));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AuthController(
                auth,
                mock(SessionService.class),
                new ClientAddress(new SecurityProperties())
        ))
                .addInterceptors(new TokenAuthInterceptor(auth))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer test-guest-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(2004));
        verify(auth, never()).profile(any());
    }
}
