package ma.ensias.devpilot.gitserver.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.*;

class ApiKeyFilterTest {

    @Test
    void rejectsUnauthenticatedSnapshotRequestWithSafeResponse() throws Exception {
        SecurityConfig.ApiKeyFilter filter =
                new SecurityConfig.ApiKeyFilter("mcp-secret", "snapshot-secret");
        MockHttpServletRequest request = request("/internal/workspace-snapshots");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString()
                .contains("AUTHENTICATION_REQUIRED"));
        assertFalse(response.getContentAsString().contains("snapshot-secret"));
        assertNull(chain.getRequest());
    }

    @Test
    void authenticatesSnapshotRouteWithDedicatedKey() throws Exception {
        SecurityConfig.ApiKeyFilter filter =
                new SecurityConfig.ApiKeyFilter("mcp-secret", "snapshot-secret");
        MockHttpServletRequest request = request("/internal/workspace-snapshots");
        request.addHeader("Authorization", "snapshot-secret");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        assertSame(request, chain.getRequest());
    }

    @Test
    void preservesExistingMcpKeyBehavior() throws Exception {
        SecurityConfig.ApiKeyFilter filter =
                new SecurityConfig.ApiKeyFilter("mcp-secret", "snapshot-secret");
        MockHttpServletRequest request = request("/mcp");
        request.addHeader("Authorization", "mcp-secret");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        assertSame(request, chain.getRequest());
    }

    private static MockHttpServletRequest request(String path) {
        MockHttpServletRequest request =
                new MockHttpServletRequest("POST", path);
        request.setServletPath(path);
        return request;
    }
}
