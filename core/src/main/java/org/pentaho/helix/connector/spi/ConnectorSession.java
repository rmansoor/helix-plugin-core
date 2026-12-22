package org.pentaho.helix.connector.spi;

import java.util.List;

/**
 * One connection's session with a native connector (CWBA-626). Used by one thread at a time; close it when done. Every
 * method throws {@link ConnectorException} with a safe message.
 */
public interface ConnectorSession extends AutoCloseable {

  /** Reaches the source and checks the settings and credentials. */
  void test();

  /** The namespaces with tables; a source with only one gives {@link Namespace#DEFAULT}. */
  List<Namespace> namespaces();

  /** The tables of a namespace. */
  List<TableRef> tables( Namespace namespace );

  /** A table's columns with their portable types. */
  TableSchema describe( TableRef table );

  /**
   * Reads a table. The rows hold exactly the requested columns (all when none), pass every filter and are no more than
   * the limit; a connector that can't push something down applies it with {@link Rows#apply}.
   */
  RowStream read( TableRef table, ReadRequest request );

  /**
   * Writes rows to a table. A connector without the {@code write} capability (or the one {@code mode} needs) throws
   * with reason UNSUPPORTED; that is the default.
   */
  default WriteResult write( TableRef table, WriteMode mode, RowStream rows ) {
    throw new ConnectorException( ConnectorException.Reason.UNSUPPORTED, "This connector can't write" );
  }

  @Override
  void close();
}
