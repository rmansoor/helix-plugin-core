/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.reporting;

import java.util.List;

/**
 * One parameter of a report, as a prompt needs it (CWBA-875).
 *
 * @param name the parameter's name, as used in a {@link RenderRequest}
 * @param label the text to show next to the input
 * @param type the Java class name of the value ({@code java.lang.String}, {@code java.util.Date}, and so on); never an
 *   engine class
 * @param defaultValue the value to start with; null for none
 * @param mandatory whether the report cannot run without a value
 * @param hidden whether the prompt should not show it
 * @param multiple whether the value is a list
 * @param choices the values to choose from; empty when any value is allowed
 * @param error the engine's complaint about the value last given, or null when it was accepted
 */
public record ReportParameter( String name, String label, String type, Object defaultValue, boolean mandatory,
                               boolean hidden, boolean multiple, List<Choice> choices, String error ) {

  /** A value a parameter may take, and the text to show for it. */
  public record Choice( Object value, String label ) { }

  public ReportParameter {
    if ( name == null || name.isBlank() ) {
      throw new IllegalArgumentException( "A parameter has a name" );
    }
    label = label == null ? name : label;
    if ( type == null || type.isBlank() ) {
      throw new IllegalArgumentException( "The parameter " + name + " has no type" );
    }
    choices = choices == null ? List.of() : List.copyOf( choices );
  }
}
