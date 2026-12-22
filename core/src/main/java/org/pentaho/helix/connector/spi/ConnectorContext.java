package org.pentaho.helix.connector.spi;

import java.time.Duration;

/** What the server gives a connector besides its settings (CWBA-626). */
public interface ConnectorContext {

  /** How long one call to the source may take; a connector stops with reason TIMEOUT after it. */
  Duration timeout();

  /** Most rows a single read may give, whatever the request says (0 = no cap). */
  default long maxRows() {
    return 0;
  }

  static ConnectorContext of( Duration timeout ) {
    return () -> timeout;
  }
}
