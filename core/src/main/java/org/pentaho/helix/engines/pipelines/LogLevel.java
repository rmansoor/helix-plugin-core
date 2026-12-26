package org.pentaho.helix.engines.pipelines;

/** How much a run logs (CWBA-883), from least to most. */
public enum LogLevel {
  NOTHING, ERROR, MINIMAL, BASIC, DETAILED, DEBUG, ROWLEVEL
}
