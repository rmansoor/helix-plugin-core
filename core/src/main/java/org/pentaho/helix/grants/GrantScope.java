/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.grants;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * What a run grant covers (CWBA-624d): the connections a run may use, each by kind, name and access, worked out when the
 * run is submitted from its pipelines. A connection named only at run time (a variable) can't be worked out; it is kept
 * as an "ask" with a description, so a call for it fails clearly instead of widening the grant.
 */
public record GrantScope( Set<Entry> entries, List<String> asks ) {

  /** The kinds of connection a grant can cover. */
  public enum Kind {
    JDBC, NATIVE, VFS;

    public String id() {
      return name().toLowerCase( Locale.ROOT );
    }
  }

  public enum Access { READ, WRITE }

  /** One connection the run may use. WRITE covers READ. */
  public record Entry( Kind kind, String name, Access access ) {
    public Entry {
      Objects.requireNonNull( kind, "kind" );
      Objects.requireNonNull( name, "name" );
      Objects.requireNonNull( access, "access" );
    }
  }

  public GrantScope {
    entries = Set.copyOf( entries );
    asks = List.copyOf( asks );
  }

  public static GrantScope of( Collection<Entry> entries, Collection<String> asks ) {
    return new GrantScope( new LinkedHashSet<>( entries ), new ArrayList<>( asks ) );
  }

  /** Whether the run may use the connection {@code name} of {@code kind} for {@code access}. */
  public boolean covers( Kind kind, String name, Access access ) {
    for ( Entry e : entries ) {
      if ( e.kind() == kind && e.name().equals( name )
        && ( e.access() == access || e.access() == Access.WRITE ) ) {
        return true;
      }
    }
    return false;
  }

  /** The connections it names, for audit lines: kind and name, no more. */
  @Override
  public String toString() {
    List<String> names = new ArrayList<>();
    entries.forEach( e -> names.add( e.kind().id() + ":" + e.name() + ":" + e.access().name().toLowerCase( Locale.ROOT ) ) );
    return "GrantScope" + names + ( asks.isEmpty() ? "" : " asks=" + asks.size() );
  }
}
