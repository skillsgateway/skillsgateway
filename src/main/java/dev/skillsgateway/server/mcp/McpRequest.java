package dev.skillsgateway.server.mcp;

import org.springframework.security.core.Authentication;

/**
 * What the front servlet established about a request, carried to the features in the transport
 * context: the route, the authenticated credential and the client address. Features read these from
 * here and never from a header.
 */
record McpRequest(McpRoute route, Authentication authentication, String source) {

    /** The transport-context key; a class name, so nothing a client sends can collide with it. */
    static final String KEY = McpRequest.class.getName();
}
