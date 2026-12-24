package dev.skillsgateway.server.mcp;

import io.github.reqstool.annotations.Requirements;
import io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport;
import jakarta.servlet.ServletConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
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
        // A status, never sendError: see StatusOnlyErrors.
        Optional<McpRoute> route = McpRoute.of(request.getPathInfo());
        if (route.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        McpRequest mcp = new McpRequest(
                route.get(), SecurityContextHolder.getContext().getAuthentication(), request.getRemoteAddr());
        request.setAttribute(ATTRIBUTE, mcp);
        try {
            transport.service(new AtTransportPath(request), new StatusOnlyErrors(response));
        } finally {
            // What was read stays counted until it has been written out.
            mcp.held().forEach(McpReadBudget.Lease::close);
        }
    }

    /**
     * The transport's refusals (405, 413, 415, 403 for a foreign origin) as plain statuses. An error
     * dispatch would leave this chain for the web chain, which answers it with its own 401.
     */
    private static final class StatusOnlyErrors extends HttpServletResponseWrapper {

        StatusOnlyErrors(HttpServletResponse response) {
            super(response);
        }

        @Override
        public void sendError(int status) {
            setStatus(status);
        }

        @Override
        public void sendError(int status, String message) throws IOException {
            setStatus(status);
            setContentType("text/plain;charset=UTF-8");
            getWriter().write(message == null ? "" : message);
        }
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
