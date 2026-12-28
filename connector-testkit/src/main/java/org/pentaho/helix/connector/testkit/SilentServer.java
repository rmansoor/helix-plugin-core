/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.connector.testkit;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Accepts connections and never answers: what a source looks like when it hangs. */
final class SilentServer implements AutoCloseable {

  private final ServerSocket socket;
  private final List<Socket> held = new CopyOnWriteArrayList<>();
  private final Thread acceptor;

  SilentServer() throws IOException {
    socket = new ServerSocket( 0, 50, InetAddress.getLoopbackAddress() );
    acceptor = new Thread( () -> {
      while ( !socket.isClosed() ) {
        try {
          held.add( socket.accept() );
        } catch ( IOException e ) {
          return;
        }
      }
    }, "connector-testkit-silent-server" );
    acceptor.setDaemon( true );
    acceptor.start();
  }

  Endpoint endpoint() {
    return new Endpoint( "127.0.0.1", socket.getLocalPort() );
  }

  /** A port on this machine where nothing listens (a socket was opened there and closed). */
  static Endpoint closedPort() throws IOException {
    try ( ServerSocket s = new ServerSocket( 0, 1, InetAddress.getLoopbackAddress() ) ) {
      return new Endpoint( "127.0.0.1", s.getLocalPort() );
    }
  }

  @Override
  public void close() {
    try {
      socket.close();
    } catch ( IOException ignored ) {
      // closing
    }
    for ( Socket s : held ) {
      try {
        s.close();
      } catch ( IOException ignored ) {
        // closing
      }
    }
  }
}
