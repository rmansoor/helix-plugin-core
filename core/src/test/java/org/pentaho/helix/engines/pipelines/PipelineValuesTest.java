/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.pipelines;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PipelineValuesTest {

  private static PipelineSource ktr() {
    return PipelineSource.ofPath( "/public/etl/load_orders.ktr" );
  }

  // ---- PipelineKind and PipelineSource

  @Test
  void theKindIsJudgedByTheFileExtensionWhateverItsCase() {
    assertEquals( PipelineKind.TRANSFORMATION, PipelineKind.ofFileName( "a.ktr" ) );
    assertEquals( PipelineKind.TRANSFORMATION, PipelineKind.ofFileName( "/x/A.KTR" ) );
    assertEquals( PipelineKind.JOB, PipelineKind.ofFileName( "nightly.kjb" ) );
    assertNull( PipelineKind.ofFileName( "report.prpt" ) );
    assertNull( PipelineKind.ofFileName( "ktr" ) );
    assertNull( PipelineKind.ofFileName( null ) );
    assertEquals( "ktr", PipelineKind.TRANSFORMATION.fileExtension() );
    assertEquals( "kjb", PipelineKind.JOB.fileExtension() );
  }

  @Test
  void aSourceIsAPathOrContentButNotBothOrNeitherAndIsAPipelineFile() {
    assertEquals( PipelineKind.TRANSFORMATION, ktr().kind() );
    ByteArrayInputStream in = new ByteArrayInputStream( new byte[0] );
    PipelineSource content = PipelineSource.ofContent( "nightly.kjb", in );
    assertSame( in, content.content() );
    assertEquals( PipelineKind.JOB, content.kind() );
    assertNull( content.path() );

    assertThrows( IllegalArgumentException.class, () -> new PipelineSource( null, null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new PipelineSource( " ", null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new PipelineSource( "/a.ktr", "a.ktr", in ) );
    assertThrows( IllegalArgumentException.class, () -> PipelineSource.ofContent( null, in ) );
    assertThrows( IllegalArgumentException.class, () -> PipelineSource.ofContent( " ", in ) );
    assertThrows( IllegalArgumentException.class, () -> new PipelineSource( "/a.ktr", "a.ktr", null ) );
    assertThrows( IllegalArgumentException.class, () -> PipelineSource.ofPath( "/public/report.prpt" ) );
    assertThrows( IllegalArgumentException.class, () -> PipelineSource.ofContent( "a.txt", in ) );
  }

  // ---- RunRequest

  @Test
  void aRequestNeedsAPipelineAndKeepsItsOwnCopyOfParametersAndVariables() {
    assertThrows( IllegalArgumentException.class, () -> RunRequest.of( null ) );
    Map<String, String> parameters = new LinkedHashMap<>();
    parameters.put( "region", "EMEA" );
    parameters.put( "empty", null );
    Map<String, String> variables = new LinkedHashMap<>( Map.of( "TMP", "/tmp" ) );
    RunRequest r = new RunRequest( ktr(), parameters, variables, LogLevel.BASIC );
    parameters.put( "later", "x" );
    variables.put( "later", "y" );
    assertEquals( List.of( "region", "empty" ), new ArrayList<>( r.parameters().keySet() ) );
    assertNull( r.parameters().get( "empty" ) );
    assertEquals( Map.of( "TMP", "/tmp" ), r.variables() );
    assertThrows( UnsupportedOperationException.class, () -> r.parameters().put( "x", "y" ) );
    assertEquals( LogLevel.BASIC, r.logLevel() );
  }

  @Test
  void aParameterOrVariableHasAName() {
    Map<String, String> nameless = new LinkedHashMap<>();
    nameless.put( " ", "x" );
    assertThrows( IllegalArgumentException.class, () -> new RunRequest( ktr(), nameless, null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new RunRequest( ktr(), null, nameless, null ) );
  }

  @Test
  void aSimpleRequestHasNoParametersVariablesOrLogLevel() {
    RunRequest r = RunRequest.of( ktr() );
    assertTrue( r.parameters().isEmpty() );
    assertTrue( r.variables().isEmpty() );
    assertNull( r.logLevel() );
    assertEquals( Map.of( "a", "b" ), r.withParameters( Map.of( "a", "b" ) ).parameters() );
    assertTrue( r.parameters().isEmpty() );
  }

  // ---- RunHandle, RunState, StepStatus, RunStatus, LogPage

  @Test
  void aHandleHasAnIdAndAStartTime() {
    assertThrows( IllegalArgumentException.class, () -> new RunHandle( " ", Instant.now() ) );
    assertThrows( IllegalArgumentException.class, () -> new RunHandle( "r1", null ) );
    assertEquals( "r1", new RunHandle( "r1", Instant.EPOCH ).runId() );
  }

  @Test
  void onlyFinishedFailedAndStoppedAreEndStates() {
    assertFalse( RunState.WAITING.ended() );
    assertFalse( RunState.RUNNING.ended() );
    assertTrue( RunState.FINISHED.ended() );
    assertTrue( RunState.FAILED.ended() );
    assertTrue( RunState.STOPPED.ended() );
  }

  @Test
  void aStatusHasAnEndTimeExactlyWhenItsStateIsAnEndState() {
    Instant start = Instant.parse( "2026-12-25T10:00:00Z" );
    assertThrows( IllegalArgumentException.class, () -> new RunStatus( "r", RunState.RUNNING, start, start, null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new RunStatus( "r", RunState.FINISHED, start, null, null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new RunStatus( " ", RunState.RUNNING, start, null, null, null ) );
    assertThrows( IllegalArgumentException.class, () -> new RunStatus( "r", null, start, null, null, null ) );
    RunStatus running = new RunStatus( "r", RunState.RUNNING, start, null, null, null );
    assertTrue( running.steps().isEmpty() );
    RunStatus failed = new RunStatus( "r", RunState.FAILED, start, start.plusSeconds( 3 ),
      List.of( new StepStatus( "Table input", "Stopped", 0, 0, 10, 0, 1 ) ), "Connection refused" );
    assertEquals( "Connection refused", failed.error() );
    assertEquals( 1, failed.steps().size() );
  }

  @Test
  void aStatusKeepsItsOwnCopyOfItsSteps() {
    List<StepStatus> steps = new ArrayList<>( List.of( new StepStatus( "a", "Running", 1, 2, 3, 4, 5 ) ) );
    RunStatus s = new RunStatus( "r", RunState.RUNNING, Instant.EPOCH, null, steps, null );
    steps.add( new StepStatus( "b", "", 0, 0, 0, 0, 0 ) );
    assertEquals( 1, s.steps().size() );
    assertThrows( UnsupportedOperationException.class, () -> s.steps().clear() );
  }

  @Test
  void aStepHasANameAndNoNegativeCounts() {
    assertThrows( IllegalArgumentException.class, () -> new StepStatus( " ", "x", 0, 0, 0, 0, 0 ) );
    assertThrows( IllegalArgumentException.class, () -> new StepStatus( "a", "x", -1, 0, 0, 0, 0 ) );
    assertThrows( IllegalArgumentException.class, () -> new StepStatus( "a", "x", 0, 0, 0, 0, -1 ) );
    assertEquals( "", new StepStatus( "a", null, 0, 0, 0, 0, 0 ).state() );
  }

  @Test
  void aLogPageContinuesWhereItsLinesEnd() {
    LogPage p = new LogPage( "r", 10, List.of( "a", "b", "c" ), 13, false );
    assertEquals( 13, p.nextLine() );
    assertThrows( IllegalArgumentException.class, () -> new LogPage( "r", 10, List.of( "a" ), 10, false ) );
    assertThrows( IllegalArgumentException.class, () -> new LogPage( "r", -1, List.of(), -1, false ) );
    assertTrue( new LogPage( "r", 0, null, 0, true ).lines().isEmpty() );
  }

  // ---- PipelineInfo, DatasetRequest, RowPage

  @Test
  void aPipelineInfoHasAKindAndNeverNullLists() {
    assertThrows( IllegalArgumentException.class, () -> new PipelineInfo( null, "n", null, null, null ) );
    PipelineInfo info = new PipelineInfo( PipelineKind.JOB, null, null, null, null );
    assertTrue( info.parameters().isEmpty() );
    assertTrue( info.stepPluginIds().isEmpty() );
    assertThrows( IllegalArgumentException.class, () -> new PipelineInfo.Parameter( " ", null, null ) );
    PipelineInfo full = new PipelineInfo( PipelineKind.TRANSFORMATION, "load", "Loads", List.of( new PipelineInfo.Parameter( "p", "1", null ) ),
      List.of( "TableInput", "TableOutput" ) );
    assertEquals( "p", full.parameters().get( 0 ).name() );
  }

  @Test
  void aDatasetRequestIsForATransformationWithAtLeastOneRow() {
    assertThrows( IllegalArgumentException.class, () -> new DatasetRequest( null, null, null, 10 ) );
    assertThrows( IllegalArgumentException.class, () -> new DatasetRequest( PipelineSource.ofPath( "/a.kjb" ), null, null, 10 ) );
    assertThrows( IllegalArgumentException.class, () -> new DatasetRequest( ktr(), null, null, 0 ) );
    DatasetRequest ok = new DatasetRequest( ktr(), Map.of( "a", "b" ), "Output", 100 );
    assertEquals( "Output", ok.stepName() );
    assertEquals( Map.of( "a", "b" ), ok.parameters() );
    assertTrue( new DatasetRequest( ktr(), null, null, 1 ).parameters().isEmpty() );
  }

  @Test
  void everyRowHasOneValuePerColumnAndTheRowsAreCopied() {
    List<RowPage.Column> columns = List.of( new RowPage.Column( "id", "java.lang.Long" ), new RowPage.Column( "name", "java.lang.String" ) );
    List<Object> row = new ArrayList<>( Arrays.asList( 1L, null ) );
    RowPage page = new RowPage( columns, List.of( row ), true );
    row.set( 0, 99L );
    assertEquals( 1L, page.rows().get( 0 ).get( 0 ) );
    assertNull( page.rows().get( 0 ).get( 1 ) );
    assertTrue( page.truncated() );
    assertThrows( UnsupportedOperationException.class, () -> page.rows().get( 0 ).set( 0, 5L ) );
    assertThrows( IllegalArgumentException.class, () -> new RowPage( columns, List.of( List.of( 1L ) ), false ) );
    assertThrows( IllegalArgumentException.class, () -> new RowPage.Column( " ", "java.lang.String" ) );
    assertThrows( IllegalArgumentException.class, () -> new RowPage.Column( "a", null ) );
    assertTrue( new RowPage( null, null, false ).rows().isEmpty() );
  }

  // ---- exceptions

  @Test
  void anExceptionCarriesAnHttpErrorStatus() {
    assertEquals( 409, new PipelineException( 409, "The run has ended" ).status() );
    Throwable cause = new RuntimeException( "boom" );
    assertSame( cause, new PipelineException( 500, "Failed", cause ).getCause() );
    assertThrows( IllegalArgumentException.class, () -> new PipelineException( 200, "x" ) );
    assertThrows( IllegalArgumentException.class, () -> new PipelineException( 600, "x" ) );
  }

  @Test
  void unavailableIsAPipelineExceptionWithStatus503AndAFixedMessage() {
    PipelineUnavailableException e = new PipelineUnavailableException();
    assertEquals( 503, e.status() );
    assertEquals( "The Pipelines runtime plugin is not installed", e.getMessage() );
    assertTrue( e instanceof PipelineException );
  }

  @Test
  void logLevelsGoFromLeastToMost() {
    assertEquals( List.of( "NOTHING", "ERROR", "MINIMAL", "BASIC", "DETAILED", "DEBUG", "ROWLEVEL" ),
      Arrays.stream( LogLevel.values() ).map( Enum::name ).toList() );
  }
}
