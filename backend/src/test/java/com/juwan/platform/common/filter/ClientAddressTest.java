package com.juwan.platform.common.filter;

import com.juwan.platform.common.config.SecurityProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ClientAddressTest {

    @Test
    void trustsOnlyTheConfiguredProxyPeer() {
        SecurityProperties properties = new SecurityProperties();
        properties.setTrustedProxyAddresses(List.of("172.30.60.10"));
        ClientAddress addresses = new ClientAddress(properties);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("172.30.60.10");
        request.addHeader("X-Real-IP", "198.51.100.42");

        assertThat(addresses.resolve(request)).isEqualTo("198.51.100.42");

        request.setRemoteAddr("172.30.60.11");
        assertThat(addresses.resolve(request)).isEqualTo("172.30.60.11");
    }

    @Test
    void fallsBackToTheSocketPeerForInvalidForwarding() {
        SecurityProperties properties = new SecurityProperties();
        properties.setTrustedProxyAddresses(List.of("172.30.60.10"));
        ClientAddress addresses = new ClientAddress(properties);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("172.30.60.10");
        request.addHeader("X-Real-IP", "198.51.100.42, 203.0.113.7");

        assertThat(addresses.resolve(request)).isEqualTo("172.30.60.10");
    }
}
