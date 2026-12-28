/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * The service interface is JDK types only (CWBA-883): a caller needs no engine on its class path. These tests check
 * that rule on every type of the package, and show how a caller uses the interface with a stand-in implementation.
 */
class PipelineServiceContractTest {

  private static final List<Class<?>> PACKAGE_TYPES = List.of( PipelineService.class, PipelineKind.class,
    PipelineSource.class, LogLevel.class, RunRequest.class, RunHandle.class, RunState.class, StepStatus.class,
    RunStatus.class, LogPage.class, PipelineInfo.class, PipelineInfo.Parameter.class, DatasetRequest.class,
    RowPage.class, RowPage.Column.class, PipelineException.class, PipelineUnavailableException.class );

  private static boolean allowed( Class<?> type ) {
    while ( type.isArray() ) {
      type = type.getComponentType();
    }
    return type.isPrimitive() || type.getName().startsWith( "java." )
      || type.getPackageName().equals( "org.pentaho.helix.engines.pipelines" );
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
  void theServiceHasExactlyTheSevenCallsOfTheDesign() {
    java.util.Set<String> names = new TreeSet<>();
    for ( Method m : PipelineService.class.getDeclaredMethods() ) {
      names.add( m.getName() );
    }
    assertEquals( java.util.Set.of( "engineVersion", "describe", "submit", "status", "stop", "log", "dataset" ), names );
  }

  /** A stand-in for the runtime plugin: runs finish at once; one run id is known. */
  private static final class Fake implements PipelineService {
    private boolean stopped;

    @Override public String engineVersion() {
      return "test";
    }

    @Override public PipelineInfo describe( InputStream pipelineFile ) {
      return new PipelineInfo( PipelineKind.TRANSFORMATION, "load", null, List.of( new PipelineInfo.Parameter( "region", null, null ) ),
        List.of( "TableInput" ) );
    }

    @Override public RunHandle submit( RunRequest request ) throws PipelineException {
      if ( request.parameters().containsKey( "bad" ) ) {
        throw new PipelineException( 400, "Unknown parameter bad" );
      }
      return new RunHandle( "run-1", Instant.EPOCH );
    }

    @Override public RunStatus status( String runId ) throws PipelineException {
      if ( !"run-1".equals( runId ) ) {
        throw new PipelineException( 404, "No such run" );
      }
      return stopped ? new RunStatus( runId, RunState.STOPPED, Instant.EPOCH, Instant.EPOCH, null, null )
        : new RunStatus( runId, RunState.RUNNING, Instant.EPOCH, null, null, null );
    }

    @Override public void stop( String runId ) throws PipelineException {
      if ( status( runId ).state().ended() ) {
        throw new PipelineException( 409, "The run has ended" );
      }
      stopped = true;
    }

    @Override public LogPage log( String runId, long fromLine, int maxLines ) throws PipelineException {
      status( runId );
      return new LogPage( runId, fromLine, List.of( "line" ), fromLine + 1, stopped );
    }

    @Override public RowPage dataset( DatasetRequest request ) {
      return new RowPage( List.of( new RowPage.Column( "id", "java.lang.Long" ) ), List.of( List.of( 1L ) ), false );
    }
  }

  @Test
  void aCallerStartsWatchesAndStopsARunThroughTheInterfaceAlone() throws Exception {
    PipelineService service = new Fake();
    RunHandle handle = service.submit( RunRequest.of( PipelineSource.ofPath( "/public/load.ktr" ) ) );
    assertEquals( RunState.RUNNING, service.status( handle.runId() ).state() );
    assertEquals( 1, service.log( handle.runId(), 0, 100 ).nextLine() );
    service.stop( handle.runId() );
    assertEquals( RunState.STOPPED, service.status( handle.runId() ).state() );
    assertTrue( service.log( handle.runId(), 1, 100 ).ended() );
  }

  @Test
  void failuresCarryTheStatusOfTheCase() throws Exception {
    PipelineService service = new Fake();
    try {
      service.submit( RunRequest.of( PipelineSource.ofPath( "/a.ktr" ) ).withParameters( Map.of( "bad", "1" ) ) );
      fail( "unknown parameter" );
    } catch ( PipelineException e ) {
      assertEquals( 400, e.status() );
    }
    try {
      service.status( "nope" );
      fail( "unknown run" );
    } catch ( PipelineException e ) {
      assertEquals( 404, e.status() );
    }
    service.stop( "run-1" );
    try {
      service.stop( "run-1" );
      fail( "already ended" );
    } catch ( PipelineException e ) {
      assertEquals( 409, e.status() );
    }
  }

  @Test
  void aCallerThatFindsNoServiceThrowsTheUnavailableException() {
    PipelineService found = null; // what PentahoSystem.get( PipelineService.class ) answers without the plugin
    try {
      if ( found == null ) {
        throw new PipelineUnavailableException();
      }
      fail( "unreachable" );
    } catch ( PipelineException e ) {
      assertEquals( 503, e.status() );
    }
  }

  @Test
  void theListOfPackageTypesCoversEveryClassOfThePackage() {
    File dir = new File( PipelineService.class.getProtectionDomain().getCodeSource().getLocation().getPath(),
      PipelineService.class.getPackageName().replace( '.', '/' ) );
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
