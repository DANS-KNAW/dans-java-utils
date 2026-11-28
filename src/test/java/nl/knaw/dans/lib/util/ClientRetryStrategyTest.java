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

import org.apache.hc.core5.http.message.BasicHttpResponse;
import org.apache.hc.core5.http.protocol.BasicHttpContext;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;

public class ClientRetryStrategyTest {
    private final BasicHttpContext context = new BasicHttpContext();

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
}
