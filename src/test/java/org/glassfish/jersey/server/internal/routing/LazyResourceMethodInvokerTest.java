package org.glassfish.jersey.server.internal.routing;

import java.io.IOException;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.annotation.Priority;
import javax.ws.rs.GET;
import javax.ws.rs.NameBinding;
import javax.ws.rs.Path;
import javax.ws.rs.WebApplicationException;
import javax.ws.rs.container.ContainerRequestContext;
import javax.ws.rs.container.ContainerRequestFilter;
import javax.ws.rs.container.ContainerResponseContext;
import javax.ws.rs.container.ContainerResponseFilter;
import javax.ws.rs.container.DynamicFeature;
import javax.ws.rs.container.ResourceInfo;
import javax.ws.rs.core.FeatureContext;
import javax.ws.rs.core.Response;
import javax.ws.rs.ext.WriterInterceptor;
import javax.ws.rs.ext.WriterInterceptorContext;

import org.glassfish.jersey.internal.Errors;
import org.glassfish.jersey.internal.MapPropertiesDelegate;
import org.glassfish.jersey.server.ApplicationHandler;
import org.glassfish.jersey.server.ContainerRequest;
import org.glassfish.jersey.server.ContainerResponse;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.server.model.ResourceMethodInvoker;

import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class LazyResourceMethodInvokerTest {

    private static final long HANG_DEADLINE_MS = 30_000;

    static final List<String> EVENTS = Collections.synchronizedList(new ArrayList<String>());
    static final Map<String, AtomicInteger> CONFIGURED = new ConcurrentHashMap<>();
    static final AtomicInteger INVOKED = new AtomicInteger();

    static volatile CountDownLatch configureEntered;
    static volatile CountDownLatch configureRelease;

    @Before
    public void reset() {
        EVENTS.clear();
        CONFIGURED.clear();
        INVOKED.set(0);
        configureEntered = null;
        configureRelease = null;
    }

    @NameBinding
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Bound {
    }

    /** Marks methods the {@link DenyFeature} guards with an aborting "auth" filter. */
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Guarded {
    }

    /** Marks methods for which {@link RecordingFeature#configure} throws. */
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Broken {
    }

    /** Marks methods for which {@link RecordingFeature#configure} records a fatal Jersey issue. */
    @Retention(RetentionPolicy.RUNTIME)
    public @interface FatalIssue {
    }

    @Path("/")
    public static class Resource {
        @GET
        @Path("a")
        @Bound
        public String a() {
            INVOKED.incrementAndGet();
            EVENTS.add("resource");
            return "a";
        }

        @GET
        @Path("b")
        public String b() {
            INVOKED.incrementAndGet();
            return "b";
        }

        @GET
        @Path("guarded")
        @Guarded
        public String guarded() {
            INVOKED.incrementAndGet();
            return "secret";
        }

        @GET
        @Path("broken")
        @Broken
        public String broken() {
            INVOKED.incrementAndGet();
            return "broken";
        }

        @GET
        @Path("fatal")
        @FatalIssue
        public String fatal() {
            INVOKED.incrementAndGet();
            return "fatal";
        }

        @Path("sub")
        public SubResource sub() {
            return new SubResource();
        }
    }

    public static class SubResource {
        @GET
        public String get() {
            INVOKED.incrementAndGet();
            return "sub";
        }
    }

    static final class RecordingRequestFilter implements ContainerRequestFilter {
        private final String name;

        RecordingRequestFilter(final String name) {
            this.name = name;
        }

        @Override
        public void filter(final ContainerRequestContext requestContext) {
            EVENTS.add("req:" + name);
        }
    }

    static final class RecordingResponseFilter implements ContainerResponseFilter {
        private final String name;

        RecordingResponseFilter(final String name) {
            this.name = name;
        }

        @Override
        public void filter(final ContainerRequestContext requestContext, final ContainerResponseContext responseContext) {
            EVENTS.add("resp:" + name);
            responseContext.getHeaders().add("X-Filtered-" + name, "1");
        }
    }

    static final class DynamicWriterInterceptor implements WriterInterceptor {
        @Override
        public void aroundWriteTo(final WriterInterceptorContext context) throws IOException, WebApplicationException {
            EVENTS.add("write:dynamic");
            context.proceed();
        }
    }

    @Priority(200)
    public static class GlobalRequestFilter implements ContainerRequestFilter {
        @Override
        public void filter(final ContainerRequestContext requestContext) {
            EVENTS.add("req:global");
        }
    }

    @Priority(200)
    public static class GlobalResponseFilter implements ContainerResponseFilter {
        @Override
        public void filter(final ContainerRequestContext requestContext, final ContainerResponseContext responseContext) {
            EVENTS.add("resp:global");
        }
    }

    @Bound
    @Priority(300)
    public static class NameBoundRequestFilter implements ContainerRequestFilter {
        @Override
        public void filter(final ContainerRequestContext requestContext) {
            EVENTS.add("req:named");
        }
    }

    public static class RecordingFeature implements DynamicFeature {
        @Override
        public void configure(final ResourceInfo resourceInfo, final FeatureContext context) {
            final Method method = resourceInfo.getResourceMethod();
            CONFIGURED.computeIfAbsent(method.getName(), k -> new AtomicInteger()).incrementAndGet();

            final CountDownLatch entered = configureEntered;
            if (entered != null) {
                entered.countDown();
                try {
                    if (!configureRelease.await(HANG_DEADLINE_MS, TimeUnit.MILLISECONDS)) {
                        throw new AssertionError("configure was never released");
                    }
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
            }

            if (method.isAnnotationPresent(Broken.class)) {
                throw new IllegalStateException("broken dynamic feature for " + method.getName());
            }
            if (method.isAnnotationPresent(FatalIssue.class)) {
                Errors.fatal(this, "fatal issue for " + method.getName());
            }

            context.register(new RecordingRequestFilter("dynamic"), 100);
            context.register(new RecordingResponseFilter("dynamic"), 100);
            context.register(new DynamicWriterInterceptor());
        }
    }

    public static class DenyFeature implements DynamicFeature {
        @Override
        public void configure(final ResourceInfo resourceInfo, final FeatureContext context) {
            if (resourceInfo.getResourceMethod().isAnnotationPresent(Guarded.class)) {
                context.register(new ContainerRequestFilter() {
                    @Override
                    public void filter(final ContainerRequestContext requestContext) {
                        requestContext.abortWith(Response.status(Response.Status.FORBIDDEN).build());
                    }
                });
            }
        }
    }

    private static ApplicationHandler app() {
        return new ApplicationHandler(new ResourceConfig(
                Resource.class,
                RecordingFeature.class,
                DenyFeature.class,
                GlobalRequestFilter.class,
                GlobalResponseFilter.class,
                NameBoundRequestFilter.class));
    }

    private static ContainerResponse get(final ApplicationHandler app, final String path) throws Exception {
        final ContainerRequest request = new ContainerRequest(
                URI.create("http://localhost/"), URI.create("http://localhost/" + path), "GET",
                null, new MapPropertiesDelegate());
        return app.apply(request).get();
    }

    @Test
    public void invokersAreNotBuiltAtStartup() throws Exception {
        final ApplicationHandler app = app();
        assertTrue("dynamic features ran at startup: " + CONFIGURED, CONFIGURED.isEmpty());

        assertEquals(200, get(app, "b").getStatus());
        assertEquals(Collections.singleton("b"), CONFIGURED.keySet());
    }

    @Test
    public void firstRequestGetsDynamicNameBoundAndGlobalProvidersInPriorityOrder() throws Exception {
        final ApplicationHandler app = app();

        final ContainerResponse response = get(app, "a");

        assertEquals(200, response.getStatus());
        assertEquals("1", response.getHeaderString("X-Filtered-dynamic"));
        assertEquals(Arrays.asList(
                "req:dynamic", "req:global", "req:named",
                "resource",
                "resp:global", "resp:dynamic",
                "write:dynamic"), EVENTS);
    }

    @Test
    public void invokerIsBuiltOncePerMethod() throws Exception {
        final ApplicationHandler app = app();

        get(app, "a");
        EVENTS.clear();
        final ContainerResponse second = get(app, "a");

        assertEquals(200, second.getStatus());
        assertEquals(1, CONFIGURED.get("a").get());
        assertTrue(EVENTS.contains("req:dynamic"));
    }

    @Test
    public void dynamicFeatureFilterGuardsFirstRequest() throws Exception {
        final ApplicationHandler app = app();

        assertEquals(403, get(app, "guarded").getStatus());
        assertEquals(403, get(app, "guarded").getStatus());
        assertEquals(0, INVOKED.get());
    }

    @Test
    public void subResourceMethodsAreBuiltLazilyWithFilters() throws Exception {
        final ApplicationHandler app = app();

        final ContainerResponse response = get(app, "sub");

        assertEquals(200, response.getStatus());
        assertEquals("1", response.getHeaderString("X-Filtered-dynamic"));
        assertEquals(1, CONFIGURED.get("get").get());
    }

    @Test
    public void buildFailureFailsEveryRequestToThatMethodWithoutInvokingIt() throws Exception {
        final ApplicationHandler app = app();

        assertBuildFailure(app, "broken", "broken dynamic feature");
        assertBuildFailure(app, "broken", "broken dynamic feature");

        assertEquals(0, INVOKED.get());
        assertEquals("a failed build must not be retried", 1, CONFIGURED.get("broken").get());
        assertEquals(200, get(app, "b").getStatus());
    }

    @Test
    public void fatalIssueDuringBuildFailsEveryRequestToThatMethod() throws Exception {
        final ApplicationHandler app = app();

        assertBuildFailure(app, "fatal", "fatal issue for fatal");
        assertBuildFailure(app, "fatal", "fatal issue for fatal");

        assertEquals(0, INVOKED.get());
        assertEquals("a failed build must not be retried", 1, CONFIGURED.get("fatal").get());
        assertEquals(200, get(app, "b").getStatus());
    }

    private static void assertBuildFailure(final ApplicationHandler app, final String path, final String message)
            throws Exception {
        try {
            final ContainerResponse response = get(app, path);
            fail("expected the request to fail, got " + response.getStatus());
        } catch (final ExecutionException e) {
            Throwable cause = e.getCause();
            while (cause != null && !String.valueOf(cause.getMessage()).contains(message)) {
                cause = cause.getCause();
            }
            if (cause == null) {
                throw new AssertionError("unexpected failure", e);
            }
        }
    }

    @Test
    public void concurrentFirstRequestsShareOneBuild() throws Exception {
        final ApplicationHandler app = app();
        configureEntered = new CountDownLatch(1);
        configureRelease = new CountDownLatch(1);

        final int waiters = 7;
        final List<RequestThread> threads = new ArrayList<>();
        final RequestThread builder = new RequestThread(app);
        threads.add(builder);
        builder.start();
        assertTrue("first request never reached configure",
                configureEntered.await(HANG_DEADLINE_MS, TimeUnit.MILLISECONDS));

        for (int i = 0; i < waiters; i++) {
            final RequestThread t = new RequestThread(app);
            threads.add(t);
            t.start();
        }

        // Precondition: every other first request is parked on the invoker's monitor while the build is in progress.
        final ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        final long t0 = System.nanoTime();
        for (final RequestThread t : threads.subList(1, threads.size())) {
            while (!blockedOnLazyInvoker(mx, t)) {
                assertTrue("request thread never blocked on the lazy invoker",
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0) < HANG_DEADLINE_MS);
                Thread.sleep(2);
            }
        }
        assertNull(builder.response);
        configureRelease.countDown();

        for (final RequestThread t : threads) {
            t.join(HANG_DEADLINE_MS);
            assertTrue("request thread hung", !t.isAlive());
            if (t.failure != null) {
                throw new AssertionError("request failed", t.failure);
            }
            assertEquals(200, t.response.getStatus());
            assertEquals("1", t.response.getHeaderString("X-Filtered-dynamic"));
        }
        assertEquals(1, CONFIGURED.get("a").get());
        assertEquals(waiters + 1, INVOKED.get());
        final Object invoker = endpoint(threads.get(0).response);
        assertTrue(invoker instanceof ResourceMethodInvoker);
        for (final RequestThread t : threads) {
            assertSame(invoker, endpoint(t.response));
        }
    }

    private static Object endpoint(final ContainerResponse response) {
        return ((UriRoutingContext) response.getRequestContext().getUriInfo()).getEndpoint();
    }

    private static boolean blockedOnLazyInvoker(final ThreadMXBean mx, final Thread t) {
        final ThreadInfo info = mx.getThreadInfo(t.getId());
        return info != null
                && info.getThreadState() == Thread.State.BLOCKED
                && info.getLockName() != null
                && info.getLockName().startsWith(LazyResourceMethodInvoker.class.getName() + "@");
    }

    private static final class RequestThread extends Thread {
        private final ApplicationHandler app;
        volatile ContainerResponse response;
        volatile Throwable failure;

        RequestThread(final ApplicationHandler app) {
            this.app = app;
            setDaemon(true);
        }

        @Override
        public void run() {
            try {
                response = get(app, "a");
            } catch (final Throwable t) {
                failure = t;
            }
        }
    }
}
