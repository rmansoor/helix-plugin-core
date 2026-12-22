package org.pentaho.helix.connector.spi;

/** What a write did (CWBA-626). */
public record WriteResult( long rowsWritten ) { }
