package com.spiraleyes.fhirviewer.service.scripting.api;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;

import com.spiraleyes.fhirviewer.server.ServerOperationException;

/**
 * Decides whether a failed write may still have reached the server.
 *
 * <p>A timeout is clearly unknown. A transport error is unknown too when it can happen after
 * the request bytes left this machine, such as a reset connection or a dropped reply. Only
 * errors that prove nothing was sent — refused, unknown host, no route — stay a plain
 * failure, so a script may safely retry those.</p>
 */
final class WriteOutcomes {

    private WriteOutcomes() {
    }

    static boolean isUnknown(ServerOperationException failure) {
        if (failure == null) {
            return false;
        }
        if (failure.kind() == ServerOperationException.Kind.TIMEOUT) {
            return true;
        }
        if (failure.kind() != ServerOperationException.Kind.UNREACHABLE) {
            return false;
        }
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 12; depth++, current = current.getCause()) {
            if (current instanceof ConnectException
                    || current instanceof UnknownHostException
                    || current instanceof NoRouteToHostException) {
                return false;
            }
        }
        return true;
    }
}
