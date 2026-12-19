package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.auth.MarketplaceReach;
import dev.skillsgateway.server.facade.FetchAuditHook;
import dev.skillsgateway.server.observability.GatewayMetrics;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import io.github.reqstool.annotations.Requirements;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.server.McpServer;
import io.modelcontextprotocol.modern.server.transport.HttpServletMcpTransport;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * The MCP surface (GW_FACADE_0037): one stateless server, one transport, one front servlet. Registered
 * only while {@code skills-gateway.mcp.enabled} is set, so a gateway that does not enable it has no MCP
 * servlet at all and {@code /mcp} is an unknown path.
 */
@Configuration
@ConditionalOnProperty(prefix = "skills-gateway.mcp", name = "enabled", havingValue = "true")
public class McpServerConfiguration {

    @Bean
    @Requirements({"GW_FACADE_0037", "GW_FACADE_0038"})
    public ServletRegistrationBean<McpFrontServlet> mcpServlet(
            MarketplaceRepository marketplaces,
            McpSettingsService settings,
            McpSkillIndexes indexes,
            FetchAuditHook ledger,
            GatewayMetrics metrics,
            MarketplaceReach reach,
            ObjectProvider<BuildProperties> build) {
        // A mapper of its own: the wire format is the protocol's, not whatever the REST API configures.
        McpJsonMapper json = new JacksonMcpJsonMapper(JsonMapper.builder().build());
        McpSkillReader reader = new McpSkillReader(
                new McpAccess(marketplaces, settings, indexes, reach), indexes, ledger, metrics, new McpReadBudget());
        BuildProperties properties = build.getIfAvailable();
        McpServer server = McpServer.builder()
                .serverInfo(McpSchema.Implementation.builder(
                                "skills-gateway", properties == null ? "dev" : properties.getVersion())
                        .build())
                .jsonMapper(json)
                .feature(new SkillsFeature(reader, json))
                .feature(new SkillResourcesFeature(reader, json))
                .build();
        HttpServletMcpTransport transport = HttpServletMcpTransport.builder(server)
                .endpoint(McpRoute.PATH)
                .jsonMapper(json)
                .contextExtractor(request -> request.getAttribute(McpFrontServlet.ATTRIBUTE) instanceof McpRequest found
                        ? McpTransportContext.create(Map.of(McpRequest.KEY, found))
                        : McpTransportContext.EMPTY)
                .build();
        ServletRegistrationBean<McpFrontServlet> registration =
                new ServletRegistrationBean<>(new McpFrontServlet(transport), McpRoute.PATH, McpRoute.PATH + "/*");
        registration.setName("mcp");
        return registration;
    }
}
