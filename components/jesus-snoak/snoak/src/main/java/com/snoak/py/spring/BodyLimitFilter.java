package com.snoak.py.spring;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.lang.NonNull;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Rejects oversized request bodies before they are parsed: by declared Content-Length (413), and for chunked bodies by
 * cutting the stream once it exceeds the limit ({@link BodyTooLargeException}, which {@link PythonController} also
 * answers with 413).
 */
final class BodyLimitFilter extends OncePerRequestFilter {
    /** Raised while reading a body that has no declared length once it runs past the limit. */
    static final class BodyTooLargeException extends IOException {
        BodyTooLargeException() { super("request body too large"); }
    }

    private final long maxBytes;

    BodyLimitFilter(long maxBytes) { this.maxBytes = maxBytes; }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest req, @NonNull HttpServletResponse res, @NonNull FilterChain chain)
            throws ServletException, IOException {
        if (req.getContentLengthLong() > maxBytes) {
            SnoakFirewall.writeError(res, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE, "request body too large");
            return;
        }
        chain.doFilter(new Limited(req, maxBytes), res);
    }

    private static final class Limited extends HttpServletRequestWrapper {
        private final long max;
        private ServletInputStream stream;

        Limited(HttpServletRequest req, long max) { super(req); this.max = max; }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (stream == null) stream = new Counting(super.getInputStream(), max);
            return stream;
        }
    }

    private static final class Counting extends ServletInputStream {
        private final ServletInputStream in;
        private final long max;
        private long read;

        Counting(ServletInputStream in, long max) { this.in = in; this.max = max; }

        private void count(long n) throws IOException {
            if (n > max - read) throw new BodyTooLargeException();
            read += n;
        }

        @Override public int read() throws IOException {
            int b = in.read();
            if (b >= 0) count(1);
            return b;
        }

        @Override public int read(byte[] buf, int off, int len) throws IOException {
            int n = in.read(buf, off, len);
            if (n > 0) count(n);
            return n;
        }

        @Override public boolean isFinished() { return in.isFinished(); }
        @Override public boolean isReady() { return in.isReady(); }
        @Override public void setReadListener(ReadListener l) { in.setReadListener(l); }
    }
}
