/* Copyright 2026 DP Knowledge System contributors; SPDX-License-Identifier: Apache-2.0 */
package net.gsantner.markor.knowledge;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import javax.net.ssl.SSLException;

/**
 * Stable, privacy-safe failure codes for opt-in model transfers. Never expose
 * Throwable.toString()/getMessage(): SAF exceptions and HTTP errors may carry
 * private paths, signed download URLs or account tokens.
 */
final class KnowledgeModelTransferDiagnostic {
    enum Operation { HTTPS_DOWNLOAD, SAF_IMPORT }

    private KnowledgeModelTransferDiagnostic() { }

    static String code(final Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 5; depth++, current = current.getCause()) {
            if (current instanceof SocketTimeoutException) return "TIMEOUT";
            if (current instanceof UnknownHostException) return "DNS_FAILURE";
            if (current instanceof ConnectException) return "NETWORK_CONNECT";
            if (current instanceof SSLException) return "TLS_FAILURE";
            if (current instanceof FileNotFoundException) return "SOURCE_UNAVAILABLE";
            if (current instanceof SecurityException) return "ACCESS_DENIED";
            if (current instanceof InterruptedIOException) return "CANCELLED";
            if (current instanceof IOException) {
                final String message = current.getMessage();
                if (message == null) continue;
                if (message.startsWith("Model download HTTP ")) {
                    final String status = message.substring("Model download HTTP ".length());
                    if (status.matches("[1-5][0-9]{2}")) {
                        if ("401".equals(status) || "403".equals(status)
                                || "404".equals(status) || "429".equals(status)) {
                            return "HTTP_" + status;
                        }
                        return status.startsWith("5") ? "HTTP_SERVER" : "HTTP_OTHER";
                    }
                }
                if (message.startsWith("Insufficient space for safe")) return "STORAGE_FULL";
                if (message.equals("Model stream stalled")) return "STREAM_STALLED";
                if (message.equals("Model transfer already in progress")) return "TRANSFER_BUSY";
                if (message.contains("SHA-256 does not match expected digest")) {
                    return "SHA_MISMATCH";
                }
                if (message.equals("Invalid GGUF container header")
                        || message.equals("Unsupported model file extension")
                        || message.equals("Model file is too small")
                        || message.equals("URL returned a web page instead of weights")) {
                    return "INVALID_MODEL_BYTES";
                }
                if (message.equals("Supply a direct .gguf or .onnx HTTPS file URL")
                        || message.equals("Only public HTTPS URLs without credentials are allowed")
                        || message.equals("Invalid model URL")) return "URL_REJECTED";
                if (message.equals("Too many download redirects")
                        || message.equals("Redirect without Location")) {
                    return "REDIRECT_REJECTED";
                }
                if (message.startsWith("Model download host resolves to a non-public")) {
                    return "ADDRESS_REJECTED";
                }
                if (message.equals("Model download host has no public DNS addresses")) {
                    return "DNS_FAILURE";
                }
                if (message.contains("Content-Range")
                        || message.equals("Incomplete HTTP download")
                        || message.equals("HTTP download exceeds declared length")) {
                    return "INCOMPLETE_TRANSFER";
                }
                if (message.startsWith("Could not create private model store")
                        || message.startsWith("Could not commit")
                        || message.startsWith("Could not install metadata")) {
                    return "STORAGE_ERROR";
                }
                if (message.equals("Missing model input")) return "SOURCE_UNAVAILABLE";
            }
        }
        if (failure instanceof IOException) return "IO_FAILURE";
        return "UNEXPECTED_FAILURE";
    }

    static String report(final Operation operation, final KnowledgeModelPolicy.Role role,
                         final Throwable failure) {
        return "DPKS MODEL TRANSFER DIAGNOSTIC v1\n"
                + "Status: FAIL\n"
                + "Operation: " + operation.name() + "\n"
                + "Role: " + (role == null ? "UNKNOWN" : role.name()) + "\n"
                + "Code: " + code(failure) + "\n"
                + "Privacy: no source URI, model filename, filesystem path, token, "
                + "exception message or note content included.\n"
                + "This code identifies a failure category, not its root cause. "
                + "No model execution is implied.\n";
    }
}
