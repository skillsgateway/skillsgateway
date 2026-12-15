package dev.skillsgateway.server.mcp;

import io.github.reqstool.annotations.Requirements;
import io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * The one servlet behind {@code /mcp} and {@code /mcp/*} (GW_FACADE_0038). It resolves the route, records
 * it with the credential the MCP chain authenticated, and hands the request to the single transport
 * under the one path that transport answers.
 */
@Requirements({"GW_FACADE_0038"})
class McpFrontServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    /** The request attribute the transport's context extractor reads. */
    static final String ATTRIBUTE = McpRequest.KEY;

    private final transient HttpServletMcpTransport transport;

    McpFrontServlet(HttpServletMcpTransport transport) {
        this.transport = transport;
    }

    @Override
    public void init(ServletConfig config) throws ServletException {
        super.init(config);
        transport.init(config);
    }

    @Override
    public void destroy() {
        transport.destroy();
        super.destroy();
    }

    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        Optional<McpRoute> route = McpRoute.of(request.getPathInfo());
        if (route.isEmpty()) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        request.setAttribute(
                ATTRIBUTE,
                new McpRequest(
                        route.get(), SecurityContextHolder.getContext().getAuthentication(), request.getRemoteAddr()));
        transport.service(new AtTransportPath(request), response);
    }

    /** The request as the transport expects it: at {@code /mcp}, its endpoint, whatever route it came by. */
    private static final class AtTransportPath extends HttpServletRequestWrapper {

        AtTransportPath(HttpServletRequest request) {
            super(request);
        }

        @Override
        public String getRequestURI() {
            return getContextPath() + McpRoute.PATH;
        }

        @Override
        public String getServletPath() {
            return McpRoute.PATH;
        }

        @Override
        public String getPathInfo() {
            return null;
        }
    }
}
