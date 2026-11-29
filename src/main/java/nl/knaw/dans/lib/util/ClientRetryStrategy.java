/*
 * Copyright (C) 2021 DANS - Data Archiving and Networked Services (info@dans.knaw.nl)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package nl.knaw.dans.lib.util;

import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.HttpRequestRetryStrategy;
import org.apache.hc.client5.http.impl.DefaultHttpRequestRetryStrategy;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.hc.core5.http.Method;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.http.protocol.HttpCoreContext;
import org.apache.hc.core5.util.TimeValue;

import java.time.Duration;
import java.util.function.Consumer;

/**
 * A retry strategy for HTTP clients that does not automatically retry requests that the server refused with a status code, unless explicitly asked.
 * <p>
 * The default strategy of Apache HttpClient 5 (and therefore of Dropwizard clients) also retries responses with status 429 (Too Many Requests) and
 * 503 (Service Unavailable), waiting as long as the Retry-After header asks. That can block a client for as long as the server is unavailable, and
 * makes its retry arrive exactly when the server becomes available again, which is undesirable if the server is unavailable to protect another system
 * from being flooded with requests. This strategy:
 * <ul>
 *     <li>retries I/O errors (for idempotent requests) as the default strategy does, up to the given number of times;</li>
 *     <li>never retries a 429 response;</li>
 *     <li>by default ({@link #failFast(int)}) never retries a 503 response either;</li>
 *     <li>with {@link #waitIfUnavailable(int, Duration, Consumer)}, retries a 503 response to a GET request that has a Retry-After header once, after the
 *     requested time, provided that this is not longer than the given maximum. Other methods are not retried, because the server may have processed part
 *     of the request before it responded.</li>
 * </ul>
 * Use it with {@link ClientProxyBuilder#retryStrategy(HttpRequestRetryStrategy)}.
 */
@Slf4j
public class ClientRetryStrategy extends DefaultHttpRequestRetryStrategy {
    /**
     * Context attribute that records that the client has already waited for the service. The execution count cannot be used for this, because it also
     * includes retries after I/O errors.
     */
    private static final String WAITED_ATTRIBUTE = ClientRetryStrategy.class.getName() + ".waited";

    private final boolean waitIfUnavailable;
    private final Duration maxWait;
    private final Consumer<Duration> onWait;

    private ClientRetryStrategy(int maxIoRetries, boolean waitIfUnavailable, Duration maxWait, Consumer<Duration> onWait) {
        super(maxIoRetries, TimeValue.ofSeconds(1L));
        this.waitIfUnavailable = waitIfUnavailable;
        this.maxWait = maxWait;
        this.onWait = onWait;
    }

    /**
     * Creates a strategy that only retries I/O errors.
     *
     * @param maxIoRetries the maximum number of retries after an I/O error
     * @return the strategy
     */
    public static ClientRetryStrategy failFast(int maxIoRetries) {
        return new ClientRetryStrategy(maxIoRetries, false, null, d -> {
        });
    }

    /**
     * Creates a strategy that retries I/O errors, and also retries a 503 response to a GET request with a Retry-After header once, after waiting the
     * requested time.
     *
     * @param maxIoRetries the maximum number of retries after an I/O error
     * @param maxWait      the maximum time to wait; if the server asks for a longer wait, the response is not retried. Null for no maximum.
     * @param onWait       called with the time to wait before waiting, e.g., to inform the user; not null
     * @return the strategy
     */
    public static ClientRetryStrategy waitIfUnavailable(int maxIoRetries, Duration maxWait, Consumer<Duration> onWait) {
        return new ClientRetryStrategy(maxIoRetries, true, maxWait, onWait);
    }

    @Override
    public boolean retryRequest(HttpResponse response, int execCount, HttpContext context) {
        if (!waitIfUnavailable || response.getCode() != HttpStatus.SC_SERVICE_UNAVAILABLE || !response.containsHeader(HttpHeaders.RETRY_AFTER)) {
            return false;
        }
        if (!isGet(context) || context.getAttribute(WAITED_ATTRIBUTE) != null) {
            return false;
        }
        var wait = Duration.ofMillis(super.getRetryInterval(response, execCount, context).toMilliseconds());
        if (maxWait != null && wait.compareTo(maxWait) > 0) {
            log.debug("Not retrying: the server asks to wait {}, which is longer than the maximum of {}", wait, maxWait);
            return false;
        }
        context.setAttribute(WAITED_ATTRIBUTE, true);
        onWait.accept(wait);
        return true;
    }

    private static boolean isGet(HttpContext context) {
        if (context == null) {
            return false;
        }
        var request = HttpCoreContext.cast(context).getRequest();
        return request != null && Method.GET.isSame(request.getMethod());
    }
}
