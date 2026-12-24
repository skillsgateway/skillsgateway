package dev.skillsgateway.server.facade;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.reqstool.annotations.SVCs;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class HeldContentBodyLimitTests {

    @Test
    @SVCs({"SVC_GW_FACADE_0052"})
    void an_oversize_body_is_refused_before_it_reaches_the_parser() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/status/v1/snapshots");
        request.setServletPath("/status/v1/snapshots");
        request.setContent(new byte[HeldContentBodyLimit.MAX_BYTES + 1]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        new HeldContentBodyLimit().doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(chain.getRequest()).isNull();
    }
}
