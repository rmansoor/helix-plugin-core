/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.stage;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The lock one process holds while it stages or applies changes under a {@link Layout}: an operating-system lock on
 * {@code .plugin-manager/lock}, so two processes started at once (two Carte, Spoon and Pan, a server and the command
 * line) never apply the same change twice. Threads of one process queue on an in-process lock first, because the
 * operating system lock belongs to the whole process. The operating system releases the lock when a process dies.
 */
public final class PluginLock implements AutoCloseable {

  /** Thrown when another process held the lock for longer than the wait. */
  public static final class Busy extends IOException {
    Busy( String message ) {
      super( message );
    }
  }

  private static final Map<Path, ReentrantLock> IN_PROCESS = new ConcurrentHashMap<>();

  private final ReentrantLock local;
  private final FileChannel channel;
  private final FileLock lock;

  private PluginLock( ReentrantLock local, FileChannel channel, FileLock lock ) {
    this.local = local;
    this.channel = channel;
    this.lock = lock;
  }

  /** Takes the lock, waiting at most {@code wait}. */
  public static PluginLock acquire( Layout layout, Duration wait ) throws IOException {
    layout.prepare();
    Path file = layout.lockFile();
    long deadline = System.nanoTime() + wait.toNanos();
    ReentrantLock local = IN_PROCESS.computeIfAbsent( file, f -> new ReentrantLock() );
    try {
      if ( !local.tryLock( Math.max( 0, deadline - System.nanoTime() ), TimeUnit.NANOSECONDS ) ) {
        throw new Busy( "another task in this process is changing plugins in " + layout.base() );
      }
    } catch ( InterruptedException e ) {
      Thread.currentThread().interrupt();
      throw new IOException( "interrupted while waiting for the plugin lock", e );
    }
    FileChannel ch = null;
    try {
      ch = FileChannel.open( file, StandardOpenOption.CREATE, StandardOpenOption.WRITE );
      while ( true ) {
        FileLock l;
        try {
          l = ch.tryLock();
        } catch ( OverlappingFileLockException e ) {
          l = null;
        }
        if ( l != null ) {
          return new PluginLock( local, ch, l );
        }
        if ( System.nanoTime() >= deadline ) {
          throw new Busy( "another process is changing plugins in " + layout.base() + " (it holds "
            + layout.lockFile() + ")" );
        }
        Thread.sleep( 50 );
      }
    } catch ( IOException | RuntimeException e ) {
      closeQuietly( ch );
      local.unlock();
      throw e;
    } catch ( InterruptedException e ) {
      closeQuietly( ch );
      local.unlock();
      Thread.currentThread().interrupt();
      throw new IOException( "interrupted while waiting for the plugin lock", e );
    }
  }

  @Override
  public void close() throws IOException {
    try {
      lock.release();
      channel.close();
    } finally {
      local.unlock();
    }
  }

  private static void closeQuietly( FileChannel ch ) {
    if ( ch != null ) {
      try {
        ch.close();
      } catch ( IOException ignored ) {
        // already failing
      }
    }
  }
}
