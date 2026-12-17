package dev.skillsgateway.server.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.McpServer;
import io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletConfig;

/** The front servlet's own decisions, without a running gateway (GW_FACADE_0038). */
class McpFrontServletTests {

    private static McpFrontServlet servlet() throws Exception {
        McpServer server = McpServer.builder()
                .serverInfo(McpSchema.Implementation.builder("test", "1").build())
                .build();
        McpFrontServlet servlet =
                new McpFrontServlet(HttpServletMcpTransport.builder(server).build());
        servlet.init(new MockServletConfig());
        return servlet;
    }

    private static MockHttpServletResponse post(McpFrontServlet servlet, String pathInfo) throws Exception {
        MockHttpServletRequest request =
                new MockHttpServletRequest("POST", "/mcp" + (pathInfo == null ? "" : pathInfo));
        request.setServletPath("/mcp");
        request.setPathInfo(pathInfo);
        request.setContentType("application/json");
        request.setContent("{}".getBytes());
        MockHttpServletResponse response = new MockHttpServletResponse();
        servlet.service(request, response);
        return response;
    }

    @Test
    void a_path_that_is_not_a_route_is_not_found_and_never_reaches_the_transport() throws Exception {
        McpFrontServlet servlet = servlet();
        for (String pathInfo : new String[] {"/", "/a/b", "/UPPER", "nested"}) {
            MockHttpServletResponse response = post(servlet, pathInfo);
            assertThat(response.getStatus()).as(pathInfo).isEqualTo(404);
        }
        assertThat(post(servlet, "/acme").getStatus())
                .as("a route reaches the transport, which reads the body")
                .isNotEqualTo(404);
    }

    @Test
    void a_destroyed_servlet_shuts_its_transport_down() throws Exception {
        McpFrontServlet servlet = servlet();
        servlet.destroy();
        assertThat(post(servlet, null).getStatus()).isEqualTo(503);
    }
}
