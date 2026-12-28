/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.reporting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The service interface is JDK types only (CWBA-875): a caller needs no engine on its class path. These tests check
 * that rule on every type of the package, and show how a caller uses the interface with a stand-in implementation.
 */
class ReportingServiceContractTest {

  private static final List<Class<?>> PACKAGE_TYPES = List.of( ReportingService.class, ReportFormat.class,
    ReportSource.class, RenderRequest.class, RenderResult.class, ParameterSet.class, ReportParameter.class,
    ReportParameter.Choice.class, ReportInfo.class, ReportingException.class, ReportingUnavailableException.class );

  private static boolean allowed( Class<?> type ) {
    while ( type.isArray() ) {
      type = type.getComponentType();
    }
    return type.isPrimitive() || type.getName().startsWith( "java." )
      || type.getPackageName().equals( "org.pentaho.helix.engines.reporting" );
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
  void theServiceHasExactlyTheFiveCallsOfTheDesign() {
    Set<String> names = new java.util.TreeSet<>();
    for ( Method m : ReportingService.class.getDeclaredMethods() ) {
      names.add( m.getName() );
    }
    assertEquals( Set.of( "engineVersion", "formats", "render", "parameters", "describe" ), names );
  }

  /** A stand-in for the runtime plugin: writes the report's path as text. */
  private static final class Fake implements ReportingService {
    @Override public String engineVersion() {
      return "test";
    }

    @Override public Set<ReportFormat> formats() {
      return EnumSet.of( ReportFormat.CSV );
    }

    @Override public RenderResult render( RenderRequest request, OutputStream out ) throws ReportingException {
      if ( !formats().contains( request.format() ) ) {
        throw new ReportingException( 400, "Not supported: " + request.format() );
      }
      try {
        out.write( String.valueOf( request.source().path() ).getBytes( StandardCharsets.UTF_8 ) );
        out.flush();
      } catch ( IOException e ) {
        throw new ReportingException( 500, "Could not write the output", e );
      }
      return new RenderResult( -1, request.format().contentType(), "Orders." + request.format().fileExtension(), null );
    }

    @Override public ParameterSet parameters( ReportSource source, Map<String, Object> values, Locale locale ) {
      return new ParameterSet( List.of( new ReportParameter( "region", "Region", "java.lang.String", null, true, false,
        false, null, values.containsKey( "region" ) ? null : "Choose a region" ) ), values.containsKey( "region" ), null );
    }

    @Override public ReportInfo describe( InputStream reportFile ) {
      return new ReportInfo( "Orders", null, null, null, List.of( "region" ) );
    }
  }

  @Test
  void aCallerRendersThroughTheInterfaceAlone() throws Exception {
    ReportingService service = new Fake();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    RenderResult result = service.render( RenderRequest.of( ReportSource.ofPath( "/public/Orders.prpt" ), ReportFormat.CSV ), out );
    assertEquals( "/public/Orders.prpt", out.toString( StandardCharsets.UTF_8 ) );
    assertEquals( "text/csv", result.contentType() );
    assertEquals( "Orders.csv", result.suggestedFileName() );
  }

  @Test
  void aRefusedRequestIsAReportingExceptionWithTheStatus() {
    try {
      new Fake().render( RenderRequest.of( ReportSource.ofPath( "/a.prpt" ), ReportFormat.PDF ), new ByteArrayOutputStream() );
      fail( "PDF is not offered by this stand-in" );
    } catch ( ReportingException e ) {
      assertEquals( 400, e.status() );
    }
  }

  @Test
  void aPromptIsBuiltFromTheParameterSet() throws Exception {
    ReportingService service = new Fake();
    ParameterSet first = service.parameters( ReportSource.ofPath( "/a.prpt" ), Map.of(), null );
    assertEquals( false, first.ready() );
    assertEquals( "Choose a region", first.parameters().get( 0 ).error() );
    ParameterSet second = service.parameters( ReportSource.ofPath( "/a.prpt" ), Map.of( "region", "EMEA" ), Locale.US );
    assertEquals( true, second.ready() );
  }

  @Test
  void aCallerThatFindsNoServiceThrowsTheUnavailableException() {
    ReportingService found = null; // what PentahoSystem.get( ReportingService.class ) answers without the plugin
    try {
      if ( found == null ) {
        throw new ReportingUnavailableException();
      }
      fail( "unreachable" );
    } catch ( ReportingException e ) {
      assertEquals( 503, e.status() );
      assertEquals( "The Reporting runtime plugin is not installed", e.getMessage() );
    }
  }

  @Test
  void theListOfPackageTypesCoversEveryClassOfThePackage() {
    java.io.File dir = new java.io.File( ReportingService.class.getProtectionDomain().getCodeSource().getLocation().getPath(),
      ReportingService.class.getPackageName().replace( '.', '/' ) );
    List<String> found = new ArrayList<>();
    for ( String file : java.util.Objects.requireNonNull( dir.list() ) ) {
      if ( file.endsWith( ".class" ) && !file.equals( "package-info.class" ) ) {
        found.add( file.substring( 0, file.length() - ".class".length() ) );
      }
    }
    for ( String name : found ) {
      String simple = name.replace( '$', '.' );
      boolean listed = PACKAGE_TYPES.stream().anyMatch( t -> t.getName().endsWith( "." + name ) );
      assertTrue( listed, "Add " + simple + " to PACKAGE_TYPES so the JDK-types-only check covers it" );
    }
  }
}
