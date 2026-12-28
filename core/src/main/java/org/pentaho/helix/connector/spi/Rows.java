/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.spi;

import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Helpers for {@link RowStream}s (CWBA-626). */
public final class Rows {

  private Rows() {
  }

  /**
   * A stream over an iterator that produces rows lazily (the iterator may read from the source as it goes).
   * {@code onClose} releases what the iterator holds; it runs once, on close or on cancel (so it should be safe to run
   * while another thread is reading, as closing a stream or socket is).
   */
  public static RowStream of( TableSchema schema, Iterator<Object[]> rows, Runnable onClose ) {
    return new IteratorStream( schema, rows, onClose );
  }

  /** A stream over rows already in memory, for tests and small results. */
  public static RowStream of( TableSchema schema, List<Object[]> rows ) {
    return of( schema, rows.iterator(), () -> { } );
  }

  /**
   * The part of {@code request} a connector didn't push down: filters (on the full rows of {@code source}), then the
   * columns, then the limit (the smaller of the request's and the context's cap). Every value is checked against its
   * column's type; a wrong one stops the stream with reason DATA. Closing or cancelling the result closes or cancels
   * {@code source}.
   */
  public static RowStream apply( RowStream source, ReadRequest request, long maxRows ) {
    TableSchema full = source.schema();
    for ( Filter f : request.filters() ) {
      Column c = full.column( f.column() ).orElseThrow( () -> {
        source.close();
        return new ConnectorException( ConnectorException.Reason.CONFIG, "The table " + full.table() + " has no column "
          + f.column() );
      } );
      for ( Object v : f.values() ) {
        if ( !c.type().accepts( v ) ) {
          source.close();
          throw new ConnectorException( ConnectorException.Reason.CONFIG, "The filter on " + c.name() + " needs "
            + c.type().json() + " values" );
        }
      }
    }
    TableSchema out;
    try {
      out = full.project( request.columns() );
    } catch ( ConnectorException e ) {
      source.close();
      throw e;
    }
    int[] pick = new int[ out.columns().size() ];
    for ( int i = 0; i < pick.length; i++ ) {
      pick[ i ] = full.indexOf( out.columns().get( i ).name() );
    }
    int[] filterAt = request.filters().stream().mapToInt( f -> full.indexOf( f.column() ) ).toArray();
    long cap = request.limit() == 0 ? maxRows : maxRows == 0 ? request.limit() : Math.min( request.limit(), maxRows );
    return new RowStream() {
      private long given;

      @Override
      public TableSchema schema() {
        return out;
      }

      @Override
      public Object[] next() {
        if ( cap > 0 && given >= cap ) {
          return null;
        }
        while ( true ) {
          Object[] row = source.next();
          if ( row == null ) {
            return null;
          }
          check( full, row );
          boolean pass = true;
          for ( int i = 0; i < filterAt.length && pass; i++ ) {
            pass = request.filters().get( i ).test( row[ filterAt[ i ] ] );
          }
          if ( pass ) {
            Object[] r = new Object[ pick.length ];
            for ( int i = 0; i < pick.length; i++ ) {
              r[ i ] = row[ pick[ i ] ];
            }
            given++;
            return r;
          }
        }
      }

      @Override
      public void cancel() {
        source.cancel();
      }

      @Override
      public void close() {
        source.close();
      }
    };
  }

  /**
   * Checks a row against its schema: the right number of values, each of its column's type.
   *
   * @throws ConnectorException with reason DATA
   */
  public static void check( TableSchema schema, Object[] row ) {
    if ( row.length != schema.columns().size() ) {
      throw new ConnectorException( ConnectorException.Reason.DATA, "A row of " + schema.table() + " has " + row.length
        + " values for " + schema.columns().size() + " columns" );
    }
    for ( int i = 0; i < row.length; i++ ) {
      Column c = schema.columns().get( i );
      if ( !c.type().accepts( row[ i ] ) ) {
        throw new ConnectorException( ConnectorException.Reason.DATA, "The column " + c.name() + " of "
          + schema.table() + " holds a " + row[ i ].getClass().getSimpleName() + ", not " + c.type().json() );
      }
      if ( row[ i ] == null && !c.nullable() ) {
        throw new ConnectorException( ConnectorException.Reason.DATA, "The column " + c.name() + " of "
          + schema.table() + " can't be empty" );
      }
    }
  }

  private static final class IteratorStream implements RowStream {
    private final TableSchema schema;
    private final Iterator<Object[]> rows;
    private final Runnable onClose;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();

    IteratorStream( TableSchema schema, Iterator<Object[]> rows, Runnable onClose ) {
      this.schema = schema;
      this.rows = rows;
      this.onClose = onClose;
    }

    @Override
    public TableSchema schema() {
      return schema;
    }

    @Override
    public Object[] next() {
      if ( cancelled.get() ) {
        throw new ConnectorException( ConnectorException.Reason.CANCELLED, "The read of " + schema.table()
          + " was cancelled" );
      }
      if ( closed.get() ) {
        throw new IllegalStateException( "closed" );
      }
      try {
        return rows.hasNext() ? rows.next() : null;
      } catch ( RuntimeException e ) {
        if ( cancelled.get() ) {
          throw new ConnectorException( ConnectorException.Reason.CANCELLED, "The read of " + schema.table()
            + " was cancelled" );
        }
        throw e;
      }
    }

    /** Stops the stream; closing what the iterator reads from also unblocks a read in progress on another thread. */
    @Override
    public void cancel() {
      if ( cancelled.compareAndSet( false, true ) && closed.compareAndSet( false, true ) ) {
        onClose.run();
      }
    }

    @Override
    public void close() {
      if ( closed.compareAndSet( false, true ) ) {
        onClose.run();
      }
    }
  }
}
