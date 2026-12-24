package dev.skillsgateway.server.mcp;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.security.core.Authentication;

/**
 * What the front servlet established about a request, carried to the features in the transport
 * context: the route, the authenticated credential and the client address. Features read these from
 * here and never from a header.
 */
record McpRequest(McpRoute route, Authentication authentication, String source, List<McpReadBudget.Lease> held) {

    McpRequest(McpRoute route, Authentication authentication, String source) {
        this(route, authentication, source, new CopyOnWriteArrayList<>());
    }

    /** The transport-context key; a class name, so nothing a client sends can collide with it. */
    static final String KEY = McpRequest.class.getName();
}
