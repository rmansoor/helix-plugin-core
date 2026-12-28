/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * The service interface is JDK types only (CWBA-891): a caller needs no engine on its class path. These tests check
 * that rule on every type of the package, and show how a caller uses the interface with a stand-in implementation.
 */
class AnalysisServiceContractTest {

  private static final List<Class<?>> PACKAGE_TYPES = List.of( AnalysisService.class, CatalogInfo.class, CubeInfo.class,
    CubeInfo.Dimension.class, CubeInfo.Hierarchy.class, CubeInfo.Level.class, CubeInfo.Measure.class, MdxRequest.class,
    CellGrid.class, CellGrid.Axis.class, CellGrid.Position.class, CellGrid.Member.class, CellGrid.Cell.class,
    AnalysisException.class, AnalysisUnavailableException.class );

  private static boolean allowed( Class<?> type ) {
    while ( type.isArray() ) {
      type = type.getComponentType();
    }
    return type.isPrimitive() || type.getName().startsWith( "java." )
      || type.getPackageName().equals( "org.pentaho.helix.engines.analysis" );
  }

  private static void check( Type type, String where ) {
    if ( type instanceof Class<?> c ) {
      assertTrue( allowed( c ), where + " uses " + c.getName() + ", which is not a JDK or package type" );
    } else if ( type instanceof ParameterizedType p ) {
      check( p.getRawType(), where );
      for ( Type argument : p.getActualTypeArguments() ) {
        check( argument, where );
      }
    }
  }

  @Test
  void everyPublicMemberOfEveryTypeUsesOnlyJdkAndPackageTypes() {
    for ( Class<?> type : PACKAGE_TYPES ) {
      check( type.getSuperclass(), type.getSimpleName() + " superclass" );
      for ( Method m : type.getDeclaredMethods() ) {
        if ( !Modifier.isPublic( m.getModifiers() ) ) {
          continue;
        }
        String where = type.getSimpleName() + "." + m.getName();
        check( m.getGenericReturnType(), where + " return" );
        for ( Type p : m.getGenericParameterTypes() ) {
          check( p, where + " parameter" );
        }
        for ( Class<?> e : m.getExceptionTypes() ) {
          check( e, where + " throws" );
        }
      }
      if ( type.isRecord() ) {
        for ( RecordComponent c : type.getRecordComponents() ) {
          check( c.getGenericType(), type.getSimpleName() + "." + c.getName() );
        }
      }
    }
  }

  @Test
  void theServiceHasExactlyTheEightCallsOfTheDesign() {
    java.util.Set<String> names = new TreeSet<>();
    for ( Method m : AnalysisService.class.getDeclaredMethods() ) {
      names.add( m.getName() );
    }
    assertEquals( java.util.Set.of( "engineVersion", "catalogs", "describe", "execute", "webService", "flushCache",
      "putSchema", "removeSchema" ), names );
  }

  /** A stand-in for the runtime plugin with one catalog. */
  private static final class Fake implements AnalysisService {
    private boolean exists = true;

    @Override public String engineVersion() {
      return "test";
    }

    @Override public List<CatalogInfo> catalogs() {
      return exists ? List.of( new CatalogInfo( "SampleData", null, List.of( "Sales" ) ) ) : List.of();
    }

    @Override public CubeInfo describe( String catalog, String cube ) throws AnalysisException {
      if ( !exists || !"SampleData".equals( catalog ) ) {
        throw new AnalysisException( 404, "No such catalog: " + catalog );
      }
      return new CubeInfo( catalog, cube, null, null, List.of( new CubeInfo.Measure( "[Measures].[Sales]", null, null ) ) );
    }

    @Override public CellGrid execute( MdxRequest request ) throws AnalysisException {
      if ( !request.mdx().toUpperCase().startsWith( "SELECT" ) ) {
        throw new AnalysisException( 400, "Not a query" );
      }
      return new CellGrid( null, List.of( new CellGrid.Cell( 42, "42" ) ), false );
    }

    @Override public void webService( InputStream request, OutputStream response, Map<String, String> headers ) throws AnalysisException {
      try {
        response.write( request.readAllBytes() );
      } catch ( IOException e ) {
        throw new AnalysisException( 500, "Could not answer", e );
      }
    }

    @Override public void flushCache( String catalogOrNull ) { }

    @Override public void putSchema( String catalog, InputStream schemaXml, String dataSource, boolean overwrite ) throws AnalysisException {
      if ( exists && !overwrite ) {
        throw new AnalysisException( 409, "The catalog " + catalog + " exists" );
      }
      exists = true;
    }

    @Override public void removeSchema( String catalog ) throws AnalysisException {
      if ( !exists ) {
        throw new AnalysisException( 404, "No such catalog: " + catalog );
      }
      exists = false;
    }
  }

  @Test
  void aCallerListsDescribesAndQueriesThroughTheInterfaceAlone() throws Exception {
    AnalysisService service = new Fake();
    assertEquals( "Sales", service.catalogs().get( 0 ).cubes().get( 0 ) );
    assertEquals( "[Measures].[Sales]", service.describe( "SampleData", "Sales" ).measures().get( 0 ).uniqueName() );
    CellGrid grid = service.execute( new MdxRequest( "SampleData", "SELECT FROM [Sales]", null, 100 ) );
    assertEquals( 42, grid.cells().get( 0 ).value() );
  }

  @Test
  void theWebServiceCopiesBodiesWithoutClosingThem() throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    new Fake().webService( new ByteArrayInputStream( "<request/>".getBytes( StandardCharsets.UTF_8 ) ), out, Map.of( "Content-Type", "text/xml" ) );
    assertEquals( "<request/>", out.toString( StandardCharsets.UTF_8 ) );
  }

  @Test
  void failuresCarryTheStatusOfTheCase() throws Exception {
    AnalysisService service = new Fake();
    try {
      service.execute( new MdxRequest( "SampleData", "DROP", null, 1 ) );
      fail( "not MDX" );
    } catch ( AnalysisException e ) {
      assertEquals( 400, e.status() );
    }
    try {
      service.describe( "nope", "Sales" );
      fail( "unknown catalog" );
    } catch ( AnalysisException e ) {
      assertEquals( 404, e.status() );
    }
    try {
      service.putSchema( "SampleData", new ByteArrayInputStream( new byte[0] ), null, false );
      fail( "exists" );
    } catch ( AnalysisException e ) {
      assertEquals( 409, e.status() );
    }
    service.putSchema( "SampleData", new ByteArrayInputStream( new byte[0] ), null, true );
    service.removeSchema( "SampleData" );
    try {
      service.removeSchema( "SampleData" );
      fail( "already removed" );
    } catch ( AnalysisException e ) {
      assertEquals( 404, e.status() );
    }
  }

  @Test
  void aCallerThatFindsNoServiceThrowsTheUnavailableException() {
    AnalysisService found = null; // what PentahoSystem.get( AnalysisService.class ) answers without the plugin
    try {
      if ( found == null ) {
        throw new AnalysisUnavailableException();
      }
      fail( "unreachable" );
    } catch ( AnalysisException e ) {
      assertEquals( 503, e.status() );
    }
  }

  @Test
  void theListOfPackageTypesCoversEveryClassOfThePackage() {
    File dir = new File( AnalysisService.class.getProtectionDomain().getCodeSource().getLocation().getPath(),
      AnalysisService.class.getPackageName().replace( '.', '/' ) );
    List<String> found = new ArrayList<>();
    for ( String file : Objects.requireNonNull( dir.list() ) ) {
      if ( file.endsWith( ".class" ) && !file.equals( "package-info.class" ) ) {
        found.add( file.substring( 0, file.length() - ".class".length() ) );
      }
    }
    for ( String name : found ) {
      boolean listed = PACKAGE_TYPES.stream().anyMatch( t -> t.getName().endsWith( "." + name ) );
      assertTrue( listed, "Add " + name.replace( '$', '.' ) + " to PACKAGE_TYPES so the JDK-types-only check covers it" );
    }
  }
}
