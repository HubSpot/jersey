package org.glassfish.jersey.server.model;

import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.inject.Inject;
import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.container.ContainerRequestContext;
import javax.ws.rs.container.ContainerResponseContext;
import javax.ws.rs.container.ContainerResponseFilter;
import javax.ws.rs.container.DynamicFeature;
import javax.ws.rs.container.ResourceInfo;
import javax.ws.rs.core.Configuration;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.FeatureContext;

import org.glassfish.jersey.internal.MapPropertiesDelegate;
import org.glassfish.jersey.server.ApplicationHandler;
import org.glassfish.jersey.server.ContainerRequest;
import org.glassfish.jersey.server.ContainerResponse;
import org.glassfish.jersey.server.ResourceConfig;

import org.glassfish.hk2.api.ServiceLocator;

import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class MethodProviderLocatorTest {

    static final Set<ServiceLocator> PLAIN_LOCATORS = Collections.newSetFromMap(new ConcurrentHashMap<ServiceLocator, Boolean>());
    static final Set<ServiceLocator> CONFIGURATION_LOCATORS =
            Collections.newSetFromMap(new ConcurrentHashMap<ServiceLocator, Boolean>());
    static final Set<Object> PLAIN_INSTANCES = Collections.newSetFromMap(new ConcurrentHashMap<Object, Boolean>());

    @Before
    public void reset() {
        PLAIN_LOCATORS.clear();
        CONFIGURATION_LOCATORS.clear();
        PLAIN_INSTANCES.clear();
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
    }

    public static class PlainFilter implements ContainerResponseFilter {
        @Context
        private ResourceInfo resourceInfo;

        @Inject
        public PlainFilter(final ServiceLocator locator) {
            PLAIN_LOCATORS.add(locator);
            PLAIN_INSTANCES.add(this);
        }

        @Override
        public void filter(final ContainerRequestContext request, final ContainerResponseContext response) {
            response.getHeaders().putSingle("X-Method", resourceInfo.getResourceMethod().getName());
        }
    }

    public static class ConfigurationFilter implements ContainerResponseFilter {
        @Context
        private Configuration configuration;

        @Inject
        public ConfigurationFilter(final ServiceLocator locator) {
            CONFIGURATION_LOCATORS.add(locator);
        }

        @Override
        public void filter(final ContainerRequestContext request, final ContainerResponseContext response) {
            response.getHeaders().putSingle("X-Has-Configuration", String.valueOf(configuration != null));
        }
    }

    public static class RegisteringFeature implements DynamicFeature {
        @Override
        public void configure(final ResourceInfo resourceInfo, final FeatureContext context) {
            context.register(PlainFilter.class);
            context.register(ConfigurationFilter.class);
        }
    }

    private static ApplicationHandler app() {
        return new ApplicationHandler(new ResourceConfig(Resource.class, RegisteringFeature.class));
    }

    private static ContainerResponse get(final ApplicationHandler app, final String path) throws Exception {
        final ContainerRequest request = new ContainerRequest(
                URI.create("http://localhost/"), URI.create("http://localhost/" + path), "GET",
                null, new MapPropertiesDelegate());
        return app.apply(request).get();
    }

    @Test
    public void itCreatesProvidersWithoutConfigurationInTheApplicationLocator() throws Exception {
        final ApplicationHandler app = app();

        assertEquals(Collections.singleton(app.getServiceLocator()), PLAIN_LOCATORS);
        assertTrue(PLAIN_INSTANCES.size() > 1);
    }

    @Test
    public void itKeepsAPerMethodLocatorForProvidersThatInjectConfiguration() throws Exception {
        final ApplicationHandler app = app();

        assertTrue(CONFIGURATION_LOCATORS.size() > 1);
        assertTrue(!CONFIGURATION_LOCATORS.contains(app.getServiceLocator()));
        assertEquals("true", get(app, "a").getHeaderString("X-Has-Configuration"));
    }

    @Test
    public void itResolvesRequestScopedContextPerRequest() throws Exception {
        final ApplicationHandler app = app();

        for (final String path : new String[] {"a", "b", "a"}) {
            final ContainerResponse response = get(app, path);
            assertEquals(200, response.getStatus());
            assertNotNull(response.getHeaderString("X-Method"));
            assertEquals(path, response.getHeaderString("X-Method"));
        }
    }

    public static class PlainProvider {
        private String name;
        private Map<String, List<Object>> values;
    }

    public static class SelfBoundedProvider<T extends Comparable<T>> {
        private T value;
    }

    public static class ProviderOfConfiguration {
        private javax.inject.Provider<Configuration> configuration;
    }

    public static class SubtypeProvider {
        private ResourceConfig configuration;
    }

    public interface CustomConfiguration extends Configuration {
    }

    public static class CustomSubtypeProvider {
        private CustomConfiguration configuration;
    }

    public static class TypeVariableProvider<T extends Configuration> {
        private T configuration;
    }

    public static class ArrayProvider {
        private Configuration[] configurations;
    }

    public static class WildcardProvider {
        private List<? extends Configuration> configurations;
    }

    public static class ConstructorProvider {
        public ConstructorProvider(final Configuration configuration) {
        }
    }

    public static class SetterProvider {
        public void setConfiguration(final Configuration configuration) {
        }
    }

    @Test
    public void itDoesNotTreatUnrelatedTypesAsConfiguration() {
        assertFalse(ResourceMethodInvoker.injectsConfiguration(PlainProvider.class));
        assertFalse(ResourceMethodInvoker.injectsConfiguration(SelfBoundedProvider.class));
    }

    @Test
    public void itDetectsConfigurationInGenericsArraysAndWildcards() {
        assertTrue(ResourceMethodInvoker.injectsConfiguration(ProviderOfConfiguration.class));
        assertTrue(ResourceMethodInvoker.injectsConfiguration(ArrayProvider.class));
        assertTrue(ResourceMethodInvoker.injectsConfiguration(WildcardProvider.class));
    }

    @Test
    public void itDetectsSubtypesAndTypeVariablesBoundedByConfiguration() {
        assertTrue(ResourceMethodInvoker.injectsConfiguration(SubtypeProvider.class));
        assertTrue(ResourceMethodInvoker.injectsConfiguration(CustomSubtypeProvider.class));
        assertTrue(ResourceMethodInvoker.injectsConfiguration(TypeVariableProvider.class));
    }

    @Test
    public void itDetectsConfigurationInConstructorAndMethodParameters() {
        assertTrue(ResourceMethodInvoker.injectsConfiguration(ConstructorProvider.class));
        assertTrue(ResourceMethodInvoker.injectsConfiguration(SetterProvider.class));
    }
}
