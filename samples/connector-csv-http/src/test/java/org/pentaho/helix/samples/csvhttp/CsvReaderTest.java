/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.samples.csvhttp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;

class CsvReaderTest {

  @Test
  void readsQuotedFieldsLineBreaksAndCrLf() {
    CsvReader r = new CsvReader( new StringReader( "a,b,c\r\n\"x, y\",\"say \"\"hi\"\"\",\"two\nlines\"\n1,,3" ) );
    assertEquals( List.of( "a", "b", "c" ), r.next() );
    assertEquals( List.of( "x, y", "say \"hi\"", "two\nlines" ), r.next() );
    assertEquals( List.of( "1", "", "3" ), r.next() );
    assertNull( r.next() );
    assertNull( r.next() );
  }

  @Test
  void anEmptyInputHasNoRecords() {
    assertNull( new CsvReader( new StringReader( "" ) ).next() );
  }

  @Test
  void aQuotedFieldAtTheEnd() {
    CsvReader r = new CsvReader( new StringReader( "a,\"b\"" ) );
    assertEquals( List.of( "a", "b" ), r.next() );
    assertNull( r.next() );
  }
}
