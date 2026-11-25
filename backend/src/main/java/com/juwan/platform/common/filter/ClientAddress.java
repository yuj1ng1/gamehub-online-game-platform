package com.juwan.platform.common.filter;

import com.juwan.platform.common.config.SecurityProperties;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

/** 限流使用直连地址，只有显式信任的反向代理能提供 X-Real-IP。 */
@Component
@RequiredArgsConstructor
public class ClientAddress {

    private static final Pattern IP_LITERAL = Pattern.compile("[0-9A-Fa-f:.]{2,45}");

    private final SecurityProperties properties;

    public String resolve(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        if (!properties.getTrustedProxyAddresses().contains(peer)) {
            return peer;
        }

        String forwarded = request.getHeader("X-Real-IP");
        if (forwarded == null
                || !IP_LITERAL.matcher(forwarded).matches()
                || (!forwarded.contains(".") && !forwarded.contains(":"))) {
            return peer;
        }

        try {
            return InetAddress.getByName(forwarded).getHostAddress();
        } catch (UnknownHostException exception) {
            return peer;
        }
    }
}
