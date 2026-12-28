/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class AnalysisValuesTest {

  private static CellGrid.Position position( String... names ) {
    List<CellGrid.Member> members = new ArrayList<>();
    for ( String n : names ) {
      members.add( new CellGrid.Member( n, null, "Level" ) );
    }
    return new CellGrid.Position( members );
  }

  private static CellGrid.Axis axis( int positions ) {
    List<CellGrid.Position> list = new ArrayList<>();
    for ( int i = 0; i < positions; i++ ) {
      list.add( position( "[M].[" + i + "]" ) );
    }
    return new CellGrid.Axis( list );
  }

  private static List<CellGrid.Cell> cells( int n ) {
    List<CellGrid.Cell> list = new ArrayList<>();
    for ( int i = 0; i < n; i++ ) {
      list.add( new CellGrid.Cell( i, String.valueOf( i ) ) );
    }
    return list;
  }

  // ---- CatalogInfo, CubeInfo

  @Test
  void aCatalogHasANameAndACopyOfItsCubes() {
    List<String> cubes = new ArrayList<>( List.of( "Sales" ) );
    CatalogInfo c = new CatalogInfo( "SampleData", null, cubes );
    cubes.add( "later" );
    assertEquals( List.of( "Sales" ), c.cubes() );
    assertNull( c.dataSource() );
    assertThrows( UnsupportedOperationException.class, () -> c.cubes().clear() );
    assertThrows( IllegalArgumentException.class, () -> new CatalogInfo( " ", null, null ) );
    assertTrue( new CatalogInfo( "x", "ds", null ).cubes().isEmpty() );
  }

  @Test
  void aCubeNamesItsPartsAndFallsBackToNamesForCaptions() {
    CubeInfo.Level level = new CubeInfo.Level( "[Time].[Year]", null );
    CubeInfo.Hierarchy hierarchy = new CubeInfo.Hierarchy( "[Time]", "Time", List.of( level ) );
    CubeInfo.Dimension dimension = new CubeInfo.Dimension( "Time", null, List.of( hierarchy ) );
    CubeInfo.Measure measure = new CubeInfo.Measure( "[Measures].[Sales]", "Sales", "#,###" );
    CubeInfo cube = new CubeInfo( "SampleData", "Sales", null, List.of( dimension ), List.of( measure ) );
    assertEquals( "Sales", cube.caption() );
    assertEquals( "Time", cube.dimensions().get( 0 ).caption() );
    assertEquals( "[Time].[Year]", cube.dimensions().get( 0 ).hierarchies().get( 0 ).levels().get( 0 ).caption() );
    assertEquals( "#,###", cube.measures().get( 0 ).formatString() );
    assertThrows( IllegalArgumentException.class, () -> new CubeInfo( " ", "Sales", null, null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new CubeInfo( "c", null, null, null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new CubeInfo.Dimension( " ", null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new CubeInfo.Hierarchy( null, null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new CubeInfo.Level( "", null ) );
    assertThrows( IllegalArgumentException.class, () -> new CubeInfo.Measure( " ", null, null ) );
    assertTrue( new CubeInfo( "c", "n", null, null, null ).dimensions().isEmpty() );
  }

  // ---- MdxRequest

  @Test
  void aQueryNeedsACatalogMdxAndAtLeastOneCell() {
    MdxRequest r = new MdxRequest( "SampleData", "SELECT FROM [Sales]", Locale.GERMANY, 1000 );
    assertEquals( Locale.GERMANY, r.locale() );
    assertNull( new MdxRequest( "c", "m", null, 1 ).locale() );
    assertThrows( IllegalArgumentException.class, () -> new MdxRequest( " ", "m", null, 1 ) );
    assertThrows( IllegalArgumentException.class, () -> new MdxRequest( "c", null, null, 1 ) );
    assertThrows( IllegalArgumentException.class, () -> new MdxRequest( "c", " ", null, 1 ) );
    assertThrows( IllegalArgumentException.class, () -> new MdxRequest( "c", "m", null, 0 ) );
  }

  // ---- CellGrid

  @Test
  void aGridHasOneCellForEachCombinationOfPositions() {
    CellGrid g = new CellGrid( List.of( axis( 2 ), axis( 3 ) ), cells( 6 ), false );
    assertEquals( 6, g.cells().size() );
    assertThrows( IllegalArgumentException.class, () -> new CellGrid( List.of( axis( 2 ), axis( 3 ) ), cells( 5 ), false ) );
    assertThrows( IllegalArgumentException.class, () -> new CellGrid( List.of( axis( 2 ), axis( 3 ) ), cells( 7 ), false ) );
  }

  @Test
  void aQueryWithNoAxesHasOneCell() {
    assertEquals( 1, new CellGrid( null, cells( 1 ), false ).cells().size() );
    assertThrows( IllegalArgumentException.class, () -> new CellGrid( null, cells( 0 ), false ) );
  }

  @Test
  void aCutGridHasFewerCellsThanItsAxesDescribe() {
    CellGrid g = new CellGrid( List.of( axis( 10 ), axis( 10 ) ), cells( 50 ), true );
    assertTrue( g.truncated() );
    assertThrows( IllegalArgumentException.class, () -> new CellGrid( List.of( axis( 2 ), axis( 3 ) ), cells( 6 ), true ) );
  }

  @Test
  void aGridKeepsItsOwnCopies() {
    List<CellGrid.Axis> axes = new ArrayList<>( List.of( axis( 1 ) ) );
    List<CellGrid.Cell> cells = new ArrayList<>( cells( 1 ) );
    CellGrid g = new CellGrid( axes, cells, false );
    axes.clear();
    cells.clear();
    assertEquals( 1, g.axes().size() );
    assertEquals( 1, g.cells().size() );
    assertThrows( UnsupportedOperationException.class, () -> g.cells().clear() );
  }

  @Test
  void aMemberHasAUniqueNameAndAPositionAtLeastOneMember() {
    assertEquals( "[Time].[2026]", new CellGrid.Member( "[Time].[2026]", null, "Year" ).caption() );
    assertThrows( IllegalArgumentException.class, () -> new CellGrid.Member( " ", "x", "y" ) );
    assertThrows( IllegalArgumentException.class, () -> new CellGrid.Position( null ) );
    assertEquals( 2, position( "[A].[1]", "[B].[2]" ).members().size() );
    assertNull( new CellGrid.Cell( null, "" ).value() );
  }

  // ---- exceptions

  @Test
  void anExceptionCarriesAnHttpErrorStatus() {
    assertEquals( 409, new AnalysisException( 409, "The catalog exists" ).status() );
    Throwable cause = new RuntimeException( "boom" );
    assertSame( cause, new AnalysisException( 500, "Failed", cause ).getCause() );
    assertThrows( IllegalArgumentException.class, () -> new AnalysisException( 200, "x" ) );
    assertThrows( IllegalArgumentException.class, () -> new AnalysisException( 600, "x" ) );
  }

  @Test
  void unavailableIsAnAnalysisExceptionWithStatus503AndAFixedMessage() {
    AnalysisUnavailableException e = new AnalysisUnavailableException();
    assertEquals( 503, e.status() );
    assertEquals( "The Analysis runtime plugin is not installed", e.getMessage() );
    assertTrue( e instanceof AnalysisException );
  }
}
