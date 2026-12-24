package dev.skillsgateway.server.observability;

import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.skillsgateway.server.config.SkillsGatewayProperties;
import dev.skillsgateway.server.storage.objectstore.ObjectStoreGitStorage;
import org.junit.jupiter.api.Test;

/** The health endpoint needs no sign-in, so its storage check is not one per request. */
class HealthProbeReuseTests {

    @Test
    void probes_close_together_reach_the_store_once() throws Exception {
        ObjectStoreGitStorage storage = mock(ObjectStoreGitStorage.class);
        SkillsGatewayProperties properties = mock(SkillsGatewayProperties.class, RETURNS_DEEP_STUBS);
        when(properties.storage().objectStore().bucket()).thenReturn("bucket");
        when(properties.storage().objectStore().region()).thenReturn("region");
        GitStorageHealthIndicator indicator = new GitStorageHealthIndicator(storage, properties);

        indicator.health();
        indicator.health();
        indicator.health();

        verify(storage, times(1)).checkReachable();
    }
}
