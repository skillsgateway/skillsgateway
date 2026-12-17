package dev.skillsgateway.server.mcp;

import dev.skillsgateway.server.roles.RoleService;
import dev.skillsgateway.server.vetting.BulkChainResult;
import io.github.reqstool.annotations.Requirements;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** One MCP settings change addressed to several marketplaces (GW_FACADE_0040). Administrator-only. */
@RestController
@RequestMapping("/api/v1")
@Requirements({"GW_FACADE_0040"})
public class McpBulkController {

    private final McpBulkService bulkService;
    private final RoleService roleService;

    public McpBulkController(McpBulkService bulkService, RoleService roleService) {
        this.bulkService = bulkService;
        this.roleService = roleService;
    }

    @PostMapping("/mcp/settings/bulk")
    @Requirements({"GW_FACADE_0040"})
    @Tag(name = "MCP")
    @Operation(
            summary = "Apply one MCP settings change to several marketplaces",
            description = "Sets the endpoint setting, sets the global setting, or removes overrides, across the"
                    + " named marketplaces, as a single act. The request's shape is validated whole: an unknown"
                    + " action or setting, a missing value or an empty selection is refused with 422 and nothing"
                    + " is stored or recorded. Each marketplace is then attempted independently: the answer is 200"
                    + " when every one succeeded and 207 when any did not, and 'results' reports the outcome per"
                    + " marketplace either way. A marketplace already holding the value, or with no override to"
                    + " clear, is unchanged and writes nothing. Each marketplace changed receives its own ledger"
                    + " entry carrying the response's correlationId. Administrator-only.")
    @ApiResponse(responseCode = "200", description = "Every named marketplace was applied or already in that state")
    @ApiResponse(responseCode = "207", description = "At least one named marketplace was refused; see 'results'")
    @ApiResponse(responseCode = "403", description = "Caller does not hold the administrative role")
    @ApiResponse(
            responseCode = "422",
            description = "Unknown action or setting, a missing value, or an empty selection")
    public ResponseEntity<BulkChainResult> bulk(@RequestBody McpBulkChange request, Authentication authentication) {
        roleService.requireAdmin(authentication);
        BulkChainResult result = bulkService.apply(request, authentication.getName());
        return ResponseEntity.status(result.whollySucceeded() ? HttpStatus.OK : HttpStatus.MULTI_STATUS)
                .body(result);
    }
}
