/*
 * Copyright 2026 The radiusward Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package io.radiusward.console.vservers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.ProcessingException;
import java.io.IOException;
import java.net.ConnectException;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

/** What the console says when the servers' management API gives no answer: never that nothing changed when it may have. */
class AnswerTest {

    private static Answer failed(Throwable cause) {
        return Answer.of(Optional.of("t"), "no token", () -> {
            throw new ProcessingException(cause);
        });
    }

    @Test
    void withoutATokenNothingIsSent() {
        for (Optional<String> none : java.util.List.of(Optional.<String>empty(), Optional.of(" "))) {
            Answer a = Answer.of(none, Answer.NO_COA_TOKEN, () -> {
                throw new AssertionError("sent");
            });
            assertEquals(Answer.NO_COA_TOKEN, a.problem());
            assertEquals(Answer.NO_COA_TOKEN, a.problemOfChange());
            assertFalse(Answer.silent(a.problem()), "each of the others would say the same at once");
        }
    }

    @Test
    void nothingChangedOnlyWhenTheRequestNeverReachedThem() {
        for (Throwable t : new Throwable[] {new ConnectException("refused"), new java.net.UnknownHostException("radius-1"),
                new java.net.NoRouteToHostException(), new IOException(new ConnectException())}) {
            assertEquals(Answer.NO_ANSWER + " Nothing was changed.", failed(t).problemOfChange(), t.toString());
        }
        for (Throwable t : new Throwable[] {new TimeoutException(), new IOException("Connection was closed"), null}) {
            assertEquals(Answer.NO_ANSWER + " The change may have been made all the same: look before you repeat it.",
                    failed(t).problemOfChange(), String.valueOf(t));
        }
        assertEquals(Answer.NO_ANSWER, failed(new TimeoutException()).problem(), "a page that only reads");
    }

    @Test
    void silenceIsKnownByItsMessage() {
        assertTrue(Answer.silent(failed(new TimeoutException()).problemOfChange()));
        assertFalse(Answer.silent(null) || Answer.silent("Refused."));
    }

    @Test
    void theServersWordsForARefusal() {
        assertEquals("in use", new Answer(409, "{\"error\":\"in use\"}", null, false).error());
        for (String other : new String[] {"", "{}", "[]", "<html>"}) {
            assertEquals("", new Answer(500, other, null, false).error(), other);
        }
        assertNull(new Answer(409, "", null, false).problemOfChange());
    }
}
