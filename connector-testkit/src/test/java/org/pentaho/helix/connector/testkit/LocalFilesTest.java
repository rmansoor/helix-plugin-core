/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pentaho.helix.connector.spi.ConnectorContext;
import org.pentaho.helix.connector.spi.ConnectorException;
import org.pentaho.helix.connector.spi.ConnectorException.Reason;
import org.pentaho.helix.connector.spi.ConnectorFiles;

/** CWBA-652: the path rules every host applies, and the test folder's files. */
class LocalFilesTest {

  @TempDir
  Path dir;

  @Test
  void pathsAreRelativeAndPlain() {
    assertEquals( "a/b.csv", ConnectorFiles.checkedPath( "a/b.csv", false ) );
    assertEquals( "a", ConnectorFiles.checkedPath( "a/", false ) );
    assertEquals( "", ConnectorFiles.checkedPath( "", true ) );
    for ( String bad : List.of( "", "/etc/passwd", "../x", "a/../b", "a/./b", "a//b", "a\\b", "a\nb", "a\u202eb",
      "a/\u2028", "C:", "c:/x", " ", "a/ /b", "x".repeat( 1025 ) ) ) {
      ConnectorException e = assertThrows( ConnectorException.class, () -> ConnectorFiles.checkedPath( bad, false ), bad );
      assertEquals( Reason.CONFIG, e.reason() );
      assertFalse( e.getMessage().contains( "\n" ) || e.getMessage().contains( "\u202e" ), e.getMessage() );
    }
  }

  @Test
  void theTestFolderListsReadsWritesAndDeletes() throws Exception {
    LocalFiles f = new LocalFiles( dir );
    for ( int i = 0; i < 5; i++ ) {
      f.write( "t/part-" + i + ".csv", new ByteArrayInputStream( ( "n\n" + i ).getBytes( StandardCharsets.UTF_8 ) ), -1, false );
    }
    f.write( "t/notes.txt", InputStream.nullInputStream(), 0, false );
    ConnectorFiles.Listing one = f.list( "t", "*.csv", 3, null );
    assertEquals( List.of( "t/part-0.csv", "t/part-1.csv", "t/part-2.csv" ), one.entries().stream().map( ConnectorFiles.Entry::path ).toList() );
    ConnectorFiles.Listing two = f.list( "t", "*.csv", 3, one.nextPage() );
    assertEquals( 2, two.entries().size() );
    assertNull( two.nextPage() );
    try ( InputStream in = f.read( "t/part-4.csv" ) ) {
      assertEquals( "n\n4", new String( in.readAllBytes(), StandardCharsets.UTF_8 ) );
    }
    assertEquals( Reason.CONFIG, assertThrows( ConnectorException.class, () -> f.write( "t/part-4.csv",
      InputStream.nullInputStream(), 0, false ) ).reason() );
    f.delete( "t/part-4.csv" );
    assertTrue( f.stat( "t/part-4.csv" ).isEmpty() );
    assertEquals( Reason.NOT_FOUND, assertThrows( ConnectorException.class, () -> f.read( "t/part-4.csv" ) ).reason() );
    assertEquals( Reason.CONFIG, assertThrows( ConnectorException.class, () -> f.delete( "t" ) ).reason() );
    LocalFiles ro = new LocalFiles( dir, true );
    assertEquals( Reason.AUTH, assertThrows( ConnectorException.class, () -> ro.delete( "t/part-0.csv" ) ).reason() );
    assertTrue( ConnectorContext.of( Duration.ofSeconds( 1 ), f ).files().isPresent() );
    assertTrue( ConnectorContext.of( Duration.ofSeconds( 1 ) ).files().isEmpty() );
  }

  @Test
  void aLinkOutOfTheFolderIsRefused( @TempDir Path outside ) throws Exception {
    Files.writeString( outside.resolve( "secret.txt" ), "x" );
    try {
      Files.createSymbolicLink( dir.resolve( "out" ), outside );
    } catch ( UnsupportedOperationException | java.io.IOException e ) {
      return; // no links on this file system
    }
    LocalFiles f = new LocalFiles( dir );
    assertThrows( ConnectorException.class, () -> f.read( "out/secret.txt" ) );
  }
}
