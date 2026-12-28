/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.reporting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ReportingValuesTest {

  private static ReportSource path() {
    return ReportSource.ofPath( "/public/Sales/Orders.prpt" );
  }

  // ---- ReportSource

  @Test
  void aSourceIsAPathOrContentButNotBothOrNeither() {
    assertEquals( "/public/a.prpt", ReportSource.ofPath( "/public/a.prpt" ).path() );
    assertNull( ReportSource.ofPath( "/public/a.prpt" ).content() );
    ByteArrayInputStream in = new ByteArrayInputStream( new byte[0] );
    ReportSource content = ReportSource.ofContent( "a.prpt", in );
    assertSame( in, content.content() );
    assertEquals( "a.prpt", content.name() );
    assertNull( content.path() );

    assertThrows( IllegalArgumentException.class, () -> new ReportSource( null, null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new ReportSource( " ", null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new ReportSource( "/a.prpt", "a.prpt", in ) );
  }

  @Test
  void contentNeedsAFileNameAndAPathHasNone() {
    ByteArrayInputStream in = new ByteArrayInputStream( new byte[0] );
    assertThrows( IllegalArgumentException.class, () -> ReportSource.ofContent( null, in ) );
    assertThrows( IllegalArgumentException.class, () -> ReportSource.ofContent( " ", in ) );
    assertThrows( IllegalArgumentException.class, () -> new ReportSource( "/a.prpt", "a.prpt", null ) );
  }

  // ---- RenderRequest

  @Test
  void aRequestNeedsAReportAndAFormat() {
    assertThrows( IllegalArgumentException.class, () -> RenderRequest.of( null, ReportFormat.PDF ) );
    assertThrows( IllegalArgumentException.class, () -> RenderRequest.of( path(), null ) );
  }

  @Test
  void aSimpleRequestAsksForEverythingWithNoParametersAndTheDefaultLocale() {
    RenderRequest r = RenderRequest.of( path(), ReportFormat.CSV );
    assertTrue( r.parameters().isEmpty() );
    assertNull( r.locale() );
    assertNull( r.page() );
    assertNull( r.maxPages() );
    assertNull( r.maxRows() );
  }

  @Test
  void aRequestKeepsItsOwnCopyOfTheParametersInTheirOrder() {
    Map<String, Object> values = new LinkedHashMap<>();
    values.put( "region", "EMEA" );
    values.put( "year", 2026 );
    values.put( "none", null );
    RenderRequest r = new RenderRequest( path(), ReportFormat.PDF, values, Locale.GERMANY, 2, 10, 500 );
    values.put( "later", "x" );
    assertEquals( List.of( "region", "year", "none" ), new ArrayList<>( r.parameters().keySet() ) );
    assertNull( r.parameters().get( "none" ) );
    assertThrows( UnsupportedOperationException.class, () -> r.parameters().put( "x", 1 ) );
    assertEquals( Locale.GERMANY, r.locale() );
  }

  @Test
  void pageAndLimitsAreOneOrMoreWhenGiven() {
    assertThrows( IllegalArgumentException.class, () -> new RenderRequest( path(), ReportFormat.PDF, null, null, 0, null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new RenderRequest( path(), ReportFormat.PDF, null, null, null, -1, null ) );
    assertThrows( IllegalArgumentException.class, () -> new RenderRequest( path(), ReportFormat.PDF, null, null, null, null, 0 ) );
    RenderRequest ok = new RenderRequest( path(), ReportFormat.PDF, null, null, 1, 1, 1 );
    assertEquals( 1, ok.page() );
  }

  @Test
  void withParametersReplacesOnlyTheParameters() {
    RenderRequest r = new RenderRequest( path(), ReportFormat.XLSX, null, Locale.FRANCE, 3, 4, 5 );
    RenderRequest withValues = r.withParameters( Map.of( "a", "b" ) );
    assertEquals( Map.of( "a", "b" ), withValues.parameters() );
    assertEquals( ReportFormat.XLSX, withValues.format() );
    assertEquals( Locale.FRANCE, withValues.locale() );
    assertEquals( 3, withValues.page() );
    assertEquals( 4, withValues.maxPages() );
    assertEquals( 5, withValues.maxRows() );
    assertTrue( r.parameters().isEmpty() );
  }

  // ---- RenderResult, ParameterSet, ReportParameter, ReportInfo

  @Test
  void aResultHasAContentTypeAndACopyOfItsWarnings() {
    List<String> warnings = new ArrayList<>( List.of( "A font was replaced" ) );
    RenderResult r = new RenderResult( 3, "application/pdf", "Orders.pdf", warnings );
    warnings.add( "later" );
    assertEquals( List.of( "A font was replaced" ), r.warnings() );
    assertTrue( new RenderResult( -1, "text/csv", "Orders.csv", null ).warnings().isEmpty() );
    assertThrows( IllegalArgumentException.class, () -> new RenderResult( -2, "text/csv", "x", null ) );
    assertThrows( IllegalArgumentException.class, () -> new RenderResult( 1, " ", "x", null ) );
    assertThrows( IllegalArgumentException.class, () -> new RenderResult( 1, null, "x", null ) );
  }

  @Test
  void aParameterNeedsANameAndATypeAndLabelsItselfByNameWhenGivenNoLabel() {
    ReportParameter p = new ReportParameter( "region", null, "java.lang.String", null, true, false, false, null, null );
    assertEquals( "region", p.label() );
    assertTrue( p.choices().isEmpty() );
    assertThrows( IllegalArgumentException.class, () -> new ReportParameter( " ", "x", "java.lang.String", null, false, false, false, null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new ReportParameter( "a", "x", null, null, false, false, false, null, null ) );
  }

  @Test
  void aParameterKeepsItsOwnCopyOfItsChoices() {
    List<ReportParameter.Choice> choices = new ArrayList<>( List.of( new ReportParameter.Choice( "E", "Europe" ) ) );
    ReportParameter p = new ReportParameter( "region", "Region", "java.lang.String", "E", false, false, false, choices, null );
    choices.add( new ReportParameter.Choice( "A", "Asia" ) );
    assertEquals( 1, p.choices().size() );
    assertThrows( UnsupportedOperationException.class, () -> p.choices().clear() );
  }

  @Test
  void aParameterSetAndAReportInfoNeverHoldNullLists() {
    ParameterSet set = new ParameterSet( null, false, null );
    assertTrue( set.parameters().isEmpty() );
    assertTrue( set.errors().isEmpty() );
    ReportInfo info = new ReportInfo( "Orders", null, null, null, null );
    assertTrue( info.parameterNames().isEmpty() );
    assertNull( info.description() );
  }

  // ---- ReportFormat

  @Test
  void everyFormatHasAContentTypeAndAnExtensionWithoutADot() {
    Set<String> extensions = new HashSet<>();
    for ( ReportFormat f : ReportFormat.values() ) {
      assertTrue( !f.contentType().isBlank() && f.contentType().contains( "/" ), f.name() );
      assertTrue( !f.fileExtension().isBlank() && !f.fileExtension().startsWith( "." ), f.name() );
      extensions.add( f.fileExtension() );
    }
    assertEquals( "application/pdf", ReportFormat.PDF.contentType() );
    assertEquals( "xlsx", ReportFormat.XLSX.fileExtension() );
    assertTrue( extensions.contains( "xls" ) && extensions.contains( "xlsx" ), "XLS and XLSX are two formats" );
  }

  // ---- exceptions

  @Test
  void anExceptionCarriesAnHttpErrorStatus() {
    assertEquals( 404, new ReportingException( 404, "No such report" ).status() );
    Throwable cause = new RuntimeException( "boom" );
    assertSame( cause, new ReportingException( 500, "Failed", cause ).getCause() );
    assertThrows( IllegalArgumentException.class, () -> new ReportingException( 200, "x" ) );
    assertThrows( IllegalArgumentException.class, () -> new ReportingException( 399, "x" ) );
    assertThrows( IllegalArgumentException.class, () -> new ReportingException( 600, "x" ) );
  }

  @Test
  void unavailableIsAReportingExceptionWithStatus503AndAFixedMessage() {
    ReportingUnavailableException e = new ReportingUnavailableException();
    assertEquals( 503, e.status() );
    assertEquals( ReportingUnavailableException.MESSAGE, e.getMessage() );
    assertTrue( e instanceof ReportingException );
  }
}
