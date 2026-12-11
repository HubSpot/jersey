package org.glassfish.jersey.server.model;

import java.net.URI;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.inject.Singleton;
import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.container.ContainerRequestContext;
import javax.ws.rs.container.ContainerResponseContext;
import javax.ws.rs.container.ContainerResponseFilter;
import javax.ws.rs.container.DynamicFeature;
import javax.ws.rs.container.ResourceInfo;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.FeatureContext;

import org.glassfish.jersey.internal.MapPropertiesDelegate;
import org.glassfish.jersey.server.ApplicationHandler;
import org.glassfish.jersey.server.ContainerRequest;
import org.glassfish.jersey.server.ContainerResponse;
import org.glassfish.jersey.server.ResourceConfig;

import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class SharedMethodProvidersTest {

    static final Set<Object> SHARED_INSTANCES = Collections.newSetFromMap(
            new ConcurrentHashMap<Object, Boolean>());
    static final Set<Object> PER_METHOD_INSTANCES = Collections.newSetFromMap(
            new ConcurrentHashMap<Object, Boolean>());

    @Before
    public void reset() {
        SHARED_INSTANCES.clear();
        PER_METHOD_INSTANCES.clear();
    }

    @Path("/")
    public static class Resource {
        @GET
        @Path("a")
        public String a() {
            return "a";
        }

        @GET
        @Path("b")
        public String b() {
            return "b";
        }

        @GET
        @Path("c")
        public String c() {
            return "c";
        }
    }

    @Singleton
    public static class SharedFilter implements ContainerResponseFilter {
        @Context
        private ResourceInfo resourceInfo;

        public SharedFilter() {
            SHARED_INSTANCES.add(this);
        }

        @Override
        public void filter(final ContainerRequestContext request, final ContainerResponseContext response) {
            response.getHeaders().putSingle("X-Shared", resourceInfo.getResourceMethod().getName());
        }
    }

    public static class PerMethodFilter implements ContainerResponseFilter {
        public PerMethodFilter() {
            PER_METHOD_INSTANCES.add(this);
        }

        @Override
        public void filter(final ContainerRequestContext request, final ContainerResponseContext response) {
        }
    }

    public static class RegisteringFeature implements DynamicFeature {
        @Override
        public void configure(final ResourceInfo resourceInfo, final FeatureContext context) {
            context.register(SharedFilter.class);
            context.register(PerMethodFilter.class);
        }
    }

    private static ContainerResponse get(final ApplicationHandler app, final String path) throws Exception {
        final ContainerRequest request = new ContainerRequest(
                URI.create("http://localhost/"), URI.create("http://localhost/" + path), "GET",
                null, new MapPropertiesDelegate());
        return app.apply(request).get();
    }

    @Test
    public void itCreatesSingletonProviderClassesOnceAcrossMethods() throws Exception {
        final ApplicationHandler app = new ApplicationHandler(new ResourceConfig(Resource.class, RegisteringFeature.class));
        for (final String path : new String[] {"a", "b", "c"}) {
            assertEquals(200, get(app, path).getStatus());
        }

        assertEquals(1, SHARED_INSTANCES.size());
        assertTrue(PER_METHOD_INSTANCES.size() > 1);
    }

    @Test
    public void itResolvesRequestScopedContextInSharedProvidersPerRequest() throws Exception {
        final ApplicationHandler app = new ApplicationHandler(new ResourceConfig(Resource.class, RegisteringFeature.class));

        for (final String path : new String[] {"a", "b", "c", "a"}) {
            final ContainerResponse response = get(app, path);
            assertEquals(path, response.getHeaderString("X-Shared"));
        }
    }
}
