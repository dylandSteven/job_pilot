package com.dyland.jobpilot.ingest;

import java.util.List;

/** Where alert emails come from. Gmail in production; a fake in tests. */
public interface MailSource {

    List<RawEmail> fetchAlerts();
}
