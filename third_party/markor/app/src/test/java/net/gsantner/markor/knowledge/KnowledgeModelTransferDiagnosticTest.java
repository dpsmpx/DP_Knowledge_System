/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import org.junit.Test;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import javax.net.ssl.SSLHandshakeException;

import static org.junit.Assert.*;

public class KnowledgeModelTransferDiagnosticTest {
    @Test public void knownHttpStatusesKeepOnlyPublicNumericCategory() {
        assertEquals("HTTP_401", code("Model download HTTP 401"));
        assertEquals("HTTP_403", code("Model download HTTP 403"));
        assertEquals("HTTP_404", code("Model download HTTP 404"));
        assertEquals("HTTP_429", code("Model download HTTP 429"));
        assertEquals("HTTP_SERVER", code("Model download HTTP 503"));
        assertEquals("HTTP_OTHER", code("Model download HTTP 418"));
        assertEquals("IO_FAILURE", code("Model download HTTP 403?token=secret"));
    }

    @Test public void knownFileAndTransferFailuresAreActionableButRedacted() {
        assertEquals("SHA_MISMATCH", code("SHA-256 does not match expected digest"));
        assertEquals("SHA_MISMATCH", code("Resumed model SHA-256 does not match expected digest"));
        assertEquals("STORAGE_FULL", code("Insufficient space for safe download"));
        assertEquals("STREAM_STALLED", code("Model stream stalled"));
        assertEquals("TRANSFER_BUSY", code("Model transfer already in progress"));
        assertEquals("STORAGE_ERROR", code("Could not commit imported model"));
        assertEquals("INCOMPLETE_TRANSFER", code("Missing exact Content-Range"));
        assertEquals("INCOMPLETE_TRANSFER", code("Incomplete HTTP download"));
        assertEquals("INVALID_MODEL_BYTES", code("URL returned a web page instead of weights"));
        assertEquals("INVALID_MODEL_BYTES", code("Invalid GGUF container header"));
        assertEquals("URL_REJECTED", code("Only public HTTPS URLs without credentials are allowed"));
        assertEquals("ADDRESS_REJECTED", code("Model download host resolves to a non-public address"));
        assertEquals("REDIRECT_REJECTED", code("Too many download redirects"));
    }

    @Test public void transportAndSafCausesUseStableCodes() {
        assertEquals("TIMEOUT", KnowledgeModelTransferDiagnostic.code(
                new SocketTimeoutException("private URL")));
        assertEquals("DNS_FAILURE", KnowledgeModelTransferDiagnostic.code(
                new UnknownHostException("private host")));
        assertEquals("NETWORK_CONNECT", KnowledgeModelTransferDiagnostic.code(
                new ConnectException("private IP")));
        assertEquals("TLS_FAILURE", KnowledgeModelTransferDiagnostic.code(
                new IOException("wrapped", new SSLHandshakeException("secret certificate"))));
        assertEquals("SOURCE_UNAVAILABLE", KnowledgeModelTransferDiagnostic.code(
                new FileNotFoundException("private SAF path")));
        assertEquals("ACCESS_DENIED", KnowledgeModelTransferDiagnostic.code(
                new SecurityException("private URI")));
        assertEquals("CANCELLED", KnowledgeModelTransferDiagnostic.code(
                new InterruptedIOException("Cancelled")));
        assertEquals("IO_FAILURE", code("vendor provided https://private-url?token=secret"));
        assertEquals("UNEXPECTED_FAILURE", KnowledgeModelTransferDiagnostic.code(
                new IllegalStateException("private path")));
    }

    @Test public void reportNeverIncludesExceptionMessageOrUserFileMetadata() {
        final String secret = "https://example.org/model.gguf?token=SENSITIVE-123";
        final String report = KnowledgeModelTransferDiagnostic.report(
                KnowledgeModelTransferDiagnostic.Operation.HTTPS_DOWNLOAD,
                KnowledgeModelPolicy.Role.EMBEDDING,
                new IOException("Private path /sdcard/notes and " + secret));
        assertTrue(report.contains("Operation: HTTPS_DOWNLOAD"));
        assertTrue(report.contains("Role: EMBEDDING"));
        assertTrue(report.contains("Code: IO_FAILURE"));
        assertFalse(report.contains(secret));
        assertFalse(report.contains("/sdcard/notes"));
        assertFalse(report.contains("SENSITIVE"));
        assertTrue(KnowledgeModelTransferDiagnostic.report(
                KnowledgeModelTransferDiagnostic.Operation.SAF_IMPORT,
                KnowledgeModelPolicy.Role.GENERATION,
                new SecurityException(secret)).contains("Code: ACCESS_DENIED"));
    }

    private static String code(final String message) {
        return KnowledgeModelTransferDiagnostic.code(new IOException(message));
    }
}
