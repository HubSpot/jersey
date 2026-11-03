package org.glassfish.jersey.server.model;

import java.net.URI;
import java.util.List;
import java.util.concurrent.Callable;

import javax.ws.rs.GET;
import javax.ws.rs.Path;

import org.glassfish.jersey.Severity;
import org.glassfish.jersey.internal.Errors;
import org.glassfish.jersey.internal.MapPropertiesDelegate;
import org.glassfish.jersey.server.ApplicationHandler;
import org.glassfish.jersey.server.ContainerRequest;
import org.glassfish.jersey.server.ContainerResponse;
import org.glassfish.jersey.server.ResourceConfig;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ResourceFromCacheTest {

    @Path("clean")
    public static class CleanResource {
        @GET
        public String get() {
            return "";
        }

        @Path("sub")
        @GET
        public String sub() {
            return "";
        }
    }

    @Path("warn")
    public static class NonPublicMethodResource {
        @GET
        public String get() {
            return "";
        }

        @GET
        @Path("hidden")
        String hidden() {
            return "";
        }
    }

    @Path("fatal")
    public static class ConflictingLocatorsResource {
        @Path("sub")
        public Object one() {
            return null;
        }

        @Path("sub")
        public Object two() {
            return null;
        }
    }

    public static class NotAResource {
    }

    @Test
    public void cleanIntrospectionIsReusedPerValidationFlag() {
        final Resource validated = Resource.from(CleanResource.class, false);
        assertNotNull(validated);
        assertSame(validated, Resource.from(CleanResource.class, false));
        assertSame(validated, Resource.from(CleanResource.class));

        final Resource unvalidated = Resource.from(CleanResource.class, true);
        assertNotNull(unvalidated);
        assertNotSame(validated, unvalidated);
        assertSame(unvalidated, Resource.from(CleanResource.class, true));
    }

    @Test
    public void nonResourceClassIsReusedAsNull() {
        assertNull(Resource.from(NotAResource.class));
        assertNull(Resource.from(NotAResource.class));
    }

    @Test
    public void warningsAreReportedOnEveryIntrospection() throws Exception {
        final Resource first = introspectExpectingWarning();
        final Resource second = introspectExpectingWarning();
        assertNotSame(first, second);
    }

    private static Resource introspectExpectingWarning() throws Exception {
        return Errors.process(new Callable<Resource>() {
            @Override
            public Resource call() {
                final Resource resource = Resource.from(NonPublicMethodResource.class, false);
                final List<Errors.ErrorMessage> issues = Errors.getErrorMessages();
                assertEquals(1, issues.size());
                assertEquals(Severity.WARNING, issues.get(0).getSeverity());
                assertTrue(issues.get(0).getMessage(), issues.get(0).getMessage().contains("hidden"));
                return resource;
            }
        });
    }

    @Test
    public void fatalIssuesThrowOnEveryIntrospection() {
        for (int i = 0; i < 2; i++) {
            try {
                Resource.from(ConflictingLocatorsResource.class);
                fail("expected fatal model errors on attempt " + i);
            } catch (Errors.ErrorMessagesException e) {
                assertFalse(e.getMessages().isEmpty());
                assertEquals(Severity.FATAL, e.getMessages().get(0).getSeverity());
            }
        }
    }

    @Test
    public void fatalIssuesReachEnclosingScopeOnEveryIntrospection() {
        for (int i = 0; i < 2; i++) {
            Errors.process(new Runnable() {
                @Override
                public void run() {
                    Resource.from(ConflictingLocatorsResource.class);
                    assertTrue(Errors.fatalIssuesFound());
                }
            });
        }
    }

    @Test(expected = UnsupportedOperationException.class)
    public void cachedHandlerClassesAreUnmodifiable() {
        Resource.from(CleanResource.class).getHandlerClasses().clear();
    }

    @Test
    public void applicationsShareCachedModelAndServeRequests() throws Exception {
        for (int i = 0; i < 2; i++) {
            final ApplicationHandler app = new ApplicationHandler(new ResourceConfig(CleanResource.class));
            final ContainerResponse response = app.apply(new ContainerRequest(
                    URI.create("http://localhost/"), URI.create("http://localhost/clean/sub"), "GET", null,
                    new MapPropertiesDelegate())).get();
            assertEquals(200, response.getStatus());
        }
    }
}
