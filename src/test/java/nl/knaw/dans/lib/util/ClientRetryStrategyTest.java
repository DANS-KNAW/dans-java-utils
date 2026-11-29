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

import org.apache.hc.client5.http.utils.DateUtils;
import org.apache.hc.core5.http.message.BasicHttpRequest;
import org.apache.hc.core5.http.message.BasicHttpResponse;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.http.protocol.HttpCoreContext;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;

public class ClientRetryStrategyTest {
    private final HttpContext context = contextFor("GET");

    private static HttpContext contextFor(String method) {
        var context = HttpCoreContext.create();
        context.setRequest(new BasicHttpRequest(method, "/"));
        return context;
    }

    private static BasicHttpResponse response(int code, String retryAfter) {
        var response = new BasicHttpResponse(code);
        if (retryAfter != null) {
            response.addHeader("Retry-After", retryAfter);
        }
        return response;
    }

    @Test
    public void failFast_never_retries_a_response() {
        var strategy = ClientRetryStrategy.failFast(2);

        assertThat(strategy.retryRequest(response(503, "1"), 1, context)).isFalse();
        assertThat(strategy.retryRequest(response(429, "1"), 1, context)).isFalse();
        assertThat(strategy.retryRequest(response(503, null), 1, context)).isFalse();
    }

    @Test
    public void waitIfUnavailable_retries_a_503_with_retry_after_once_and_reports_the_wait() {
        var waits = new ArrayList<Duration>();
        var strategy = ClientRetryStrategy.waitIfUnavailable(2, null, waits::add);

        assertThat(strategy.retryRequest(response(503, "60"), 1, context)).isTrue();
        assertThat(strategy.retryRequest(response(503, "60"), 2, context)).isFalse();
        assertThat(waits).containsExactly(Duration.ofSeconds(60));
        // A new request gets a new context
        assertThat(strategy.retryRequest(response(503, "60"), 1, contextFor("GET"))).isTrue();
        assertThat(strategy.getRetryInterval(response(503, "60"), 1, context).toSeconds()).isEqualTo(60);
    }

    @Test
    public void waitIfUnavailable_does_not_retry_a_503_without_retry_after_or_other_codes() {
        var strategy = ClientRetryStrategy.waitIfUnavailable(2, null, d -> {
        });

        assertThat(strategy.retryRequest(response(503, null), 1, context)).isFalse();
        assertThat(strategy.retryRequest(response(429, "1"), 1, context)).isFalse();
        assertThat(strategy.retryRequest(response(500, "1"), 1, context)).isFalse();
    }

    @Test
    public void waitIfUnavailable_does_not_retry_if_the_server_asks_to_wait_longer_than_the_maximum() {
        var waits = new ArrayList<Duration>();
        var strategy = ClientRetryStrategy.waitIfUnavailable(2, Duration.ofMinutes(1), waits::add);

        assertThat(strategy.retryRequest(response(503, "61"), 1, context)).isFalse();
        assertThat(strategy.retryRequest(response(503, "60"), 1, context)).isTrue();
        assertThat(waits).containsExactly(Duration.ofSeconds(60));
    }

    @Test
    public void waitIfUnavailable_does_not_retry_methods_other_than_get() {
        var strategy = ClientRetryStrategy.waitIfUnavailable(2, null, d -> {
        });

        for (var method : new String[] { "POST", "PUT", "DELETE", "PATCH" }) {
            assertThat(strategy.retryRequest(response(503, "1"), 1, contextFor(method))).as(method).isFalse();
        }
        assertThat(strategy.retryRequest(response(503, "1"), 1, HttpCoreContext.create())).isFalse();
        assertThat(strategy.retryRequest(response(503, "1"), 1, null)).isFalse();
    }

    @Test
    public void waitIfUnavailable_retries_a_503_after_retries_for_io_errors() {
        var strategy = ClientRetryStrategy.waitIfUnavailable(2, null, d -> {
        });

        assertThat(strategy.retryRequest(response(503, "1"), 3, context)).isTrue();
        assertThat(strategy.retryRequest(response(503, "1"), 4, context)).isFalse();
    }

    @Test
    public void waitIfUnavailable_supports_retry_after_as_a_date() {
        var waits = new ArrayList<Duration>();
        var strategy = ClientRetryStrategy.waitIfUnavailable(2, null, waits::add);

        assertThat(strategy.retryRequest(response(503, DateUtils.formatStandardDate(Instant.now().plusSeconds(60))), 1, context)).isTrue();
        assertThat(waits).singleElement().satisfies(wait -> assertThat(wait).isBetween(Duration.ofSeconds(50), Duration.ofSeconds(60)));
    }

    @Test
    public void io_errors_are_retried_up_to_the_maximum_for_idempotent_requests_only() {
        var get = new BasicHttpRequest("GET", "/");
        IOException error = new SocketException("Connection reset");
        for (var strategy : new ClientRetryStrategy[] { ClientRetryStrategy.failFast(2), ClientRetryStrategy.waitIfUnavailable(2, null, d -> {
        }) }) {
            assertThat(strategy.retryRequest(get, error, 1, context)).isTrue();
            assertThat(strategy.retryRequest(get, error, 2, context)).isTrue();
            assertThat(strategy.retryRequest(get, error, 3, context)).isFalse();
            assertThat(strategy.retryRequest(get, new SocketTimeoutException(), 1, context)).isFalse();
            assertThat(strategy.retryRequest(new BasicHttpRequest("POST", "/"), error, 1, context)).isFalse();
        }
        assertThat(ClientRetryStrategy.failFast(0).retryRequest(get, error, 1, context)).isFalse();
    }
}
