package org.glassfish.jersey.server.internal.routing;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.glassfish.jersey.Severity;
import org.glassfish.jersey.internal.Errors;
import org.glassfish.jersey.internal.util.Producer;
import org.glassfish.jersey.internal.util.collection.Value;
import org.glassfish.jersey.process.internal.RequestScope;
import org.glassfish.jersey.server.internal.ProcessingProviders;
import org.glassfish.jersey.server.model.ResourceMethod;
import org.glassfish.jersey.server.model.ResourceMethodInvoker;

/**
 * Builds a resource method's {@link ResourceMethodInvoker} (dispatcher, dynamic features, name-bound providers)
 * the first time the method is matched instead of when the routing tree is built.
 * <p>
 * A failed build is remembered: that request and every later request to the method fail, so the method can never
 * run without the filters its dynamic features would have bound.
 */
final class LazyResourceMethodInvoker implements Value<ResourceMethodInvoker> {

    private static final Logger LOGGER = Logger.getLogger(LazyResourceMethodInvoker.class.getName());

    private final ResourceMethodInvoker.Builder builder;
    private final ResourceMethod method;
    private final ProcessingProviders processingProviders;
    private final RequestScope requestScope;

    private volatile ResourceMethodInvoker invoker;
    // Guarded by this.
    private Throwable failure;

    LazyResourceMethodInvoker(final ResourceMethodInvoker.Builder builder,
                              final ResourceMethod method,
                              final ProcessingProviders processingProviders,
                              final RequestScope requestScope) {
        this.builder = builder;
        this.method = method;
        this.processingProviders = processingProviders;
        this.requestScope = requestScope;
    }

    @Override
    public ResourceMethodInvoker get() {
        final ResourceMethodInvoker built = invoker;
        if (built != null) {
            return built;
        }
        synchronized (this) {
            if (invoker != null) {
                return invoker;
            }
            if (failure != null) {
                throw new IllegalStateException("Resource method invoker for " + method + " failed to build earlier",
                        failure);
            }
            try {
                invoker = build();
                return invoker;
            } catch (final RuntimeException | LinkageError e) {
                failure = e;
                LOGGER.log(Level.SEVERE, "Failed to build resource method invoker for " + method, e);
                throw e;
            }
        }
    }

    private ResourceMethodInvoker build() {
        // Eagerly this ran during application init, outside any request; a throwaway scope keeps providers that
        // dynamic features register from capturing the triggering request's scoped instances.
        return Errors.process(new Producer<ResourceMethodInvoker>() {
            @Override
            public ResourceMethodInvoker call() {
                final int issuesBefore = Errors.getErrorMessages().size();
                final ResourceMethodInvoker built = requestScope.runInScope(new Producer<ResourceMethodInvoker>() {
                    @Override
                    public ResourceMethodInvoker call() {
                        return builder.build(method, processingProviders);
                    }
                });
                // Init failed on fatal Errors, but here the request's Errors context is outermost and would only
                // log them, so fail the build ourselves.
                final List<Errors.ErrorMessage> issues = Errors.getErrorMessages();
                final List<String> fatal = new ArrayList<>();
                for (final Errors.ErrorMessage issue : issues.subList(issuesBefore, issues.size())) {
                    if (issue.getSeverity() == Severity.FATAL) {
                        fatal.add(issue.getMessage());
                    }
                }
                if (!fatal.isEmpty()) {
                    throw new IllegalStateException("Fatal issues building resource method invoker for " + method
                            + ": " + fatal);
                }
                return built;
            }
        });
    }
}
