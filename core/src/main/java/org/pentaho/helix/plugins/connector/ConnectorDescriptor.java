/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.plugins.connector;

import java.util.List;
import java.util.Optional;
import org.pentaho.helix.plugins.version.VersionRange;

/**
 * One connector, as its {@code connector.json} describes it (CWBA-617). A connector plugin carries one descriptor per
 * connector at {@code server/connectors/<id>/connector.json}, its jars in {@code server/connectors/<id>/lib/}. Read with
 * {@link ConnectorReader}; the format is schema/connector.schema.json and docs/connector-format.md.
 */
public record ConnectorDescriptor(
  int descriptorVersion,
  String id,
  String name,
  String description,
  Category category,
  Kind kind,
  Jdbc jdbc,
  Native nativeImpl,
  Driver driver,
  List<Property> properties,
  List<Auth> auth,
  List<Capability> capabilities,
  Limits limits,
  boolean workersDefault
) {

  /** A descriptor without {@code workersDefault}: new connections start usable by workers (CWBA-1369). */
  public ConnectorDescriptor( int descriptorVersion, String id, String name, String description, Category category,
                              Kind kind, Jdbc jdbc, Native nativeImpl, Driver driver, List<Property> properties,
                              List<Auth> auth, List<Capability> capabilities, Limits limits ) {
    this( descriptorVersion, id, name, description, category, kind, jdbc, nativeImpl, driver, properties, auth,
      capabilities, limits, true );
  }

  /** Where a descriptor sits inside a package's server part, and inside an installed plugin's folder. */
  public static final String FOLDER = "connectors";
  public static final String FILE = "connector.json";
  public static final String LIB = "lib";

  public enum Category { DATABASE, WAREHOUSE, LAKEHOUSE, FILES, NOSQL, SEARCH, STREAMING, SAAS, API }

  public enum Kind { JDBC, NATIVE }

  public enum Capability {
    READ, WRITE, REPLACE, UPSERT, BULK_LOAD, PUSHDOWN, BROWSE, SQL, TEST, TRANSACTIONS,
    /** CWBA-1370: a JDBC connector whose driver is a {@link org.pentaho.helix.connector.spi.FilesFolder}. */
    FILES,
    /** CWBA-1371: a JDBC connector whose driver is a {@link org.pentaho.helix.connector.spi.DataFolder}. */
    DATA_FOLDER;

    public String json() {
      return name().toLowerCase( java.util.Locale.ROOT ).replace( '_', '-' );
    }
  }

  /**
   * A property's type. {@code VFS_CONNECTION} ({@code vfs-connection} in JSON, CWBA-652) holds the id of one of the
   * server's VFS connections, chosen from those the user may use; the host gives the connector that connection's files
   * ({@code ConnectorContext.files()}). {@code SERVER_CHOICE} ({@code server-choice}, CWBA-1061) holds one of the
   * names in a server setting the administrator sets ({@link Property#choicesFrom()}); the form lists those names
   * only ({@link ServerChoices}).
   */
  public enum PropertyType { STRING, INT, BOOL, ENUM, FILE, TEXT, VFS_CONNECTION, SERVER_CHOICE }

  /** A JDBC connector: the driver class, the URL it builds and the URL prefixes it may be given. */
  public record Jdbc( String driverClass, String urlTemplate, List<String> urlPrefixes, String kettleType,
                      String platformDialect, String validationQuery, String handshakeTimeoutProperty ) {

    public Jdbc( String driverClass, String urlTemplate, List<String> urlPrefixes, String kettleType,
                 String platformDialect, String validationQuery ) {
      this( driverClass, urlTemplate, urlPrefixes, kettleType, platformDialect, validationQuery, null );
    }

    /** Whether {@code url} is one this connector's driver may be given: it starts with one of its prefixes. */
    public boolean accepts( String url ) {
      return url != null && urlPrefixes.stream().anyMatch( url::startsWith );
    }
  }

  /** A native connector: the class that implements the connector SPI. */
  public record Native( String factoryClass ) { }

  /**
   * Where the connector's jars come from. {@code customer}: the customer supplies {@code files}, which load only when
   * they match {@code acceptedVersions} and/or {@code acceptedSha256}; {@code downloadUrl} is shown, never fetched.
   * {@code nativeCode}: the driver loads a native library that holds on to its classes (JNI global references), so its
   * class loader can never be unloaded; the registry keeps one such loader per connector and set of jars, and reuses
   * it when the connector loads again. For a customer driver (CWBA-772), {@code name}, {@code licence} and
   * {@code licenceUrl} are shown to the administrator, and {@code className} must be in the supplied jars.
   */
  public record Driver( Source source, List<String> files, VersionRange acceptedVersions, List<String> acceptedSha256,
                        String downloadUrl, boolean nativeCode, String name, String className, String licence,
                        String licenceUrl ) {
    public static final Driver BUNDLED = new Driver( Source.BUNDLED, List.of(), null, List.of(), null, false );

    public Driver( Source source, List<String> files, VersionRange acceptedVersions, List<String> acceptedSha256,
                   String downloadUrl ) {
      this( source, files, acceptedVersions, acceptedSha256, downloadUrl, false );
    }

    public Driver( Source source, List<String> files, VersionRange acceptedVersions, List<String> acceptedSha256,
                   String downloadUrl, boolean nativeCode ) {
      this( source, files, acceptedVersions, acceptedSha256, downloadUrl, nativeCode, null, null, null, null );
    }

    public enum Source { BUNDLED, CUSTOMER }
  }

  public record ShowWhen( String property, List<Object> equals ) { }

  /**
   * A setting of a connection. {@code choicesFrom}: for a {@code server-choice}, the server setting (a Java system
   * property {@code helix.<connector id>.<name>}) whose names are the choices; null otherwise.
   */
  public record Property( String name, String label, PropertyType type, boolean required, Object defaultValue,
                          boolean secret, List<String> values, String group, ShowWhen showWhen, String help,
                          String choicesFrom ) {

    public Property( String name, String label, PropertyType type, boolean required, Object defaultValue,
                     boolean secret, List<String> values, String group, ShowWhen showWhen, String help ) {
      this( name, label, type, required, defaultValue, secret, values, group, showWhen, help, null );
    }
  }

  public record Auth( String id, String label, List<String> properties ) { }

  public record Limits( Integer connectTimeoutSeconds, Integer queryTimeoutSeconds, Integer fetchSize,
                        Integer maxPoolSize ) {
    public static final Limits NONE = new Limits( null, null, null, null );
  }

  public boolean can( Capability c ) {
    return capabilities.contains( c );
  }

  public Optional<Property> property( String propertyName ) {
    return properties.stream().filter( p -> p.name().equals( propertyName ) ).findFirst();
  }

  /** The names of the properties marked secret: stored encrypted, write-only, never logged. */
  public List<String> secretProperties() {
    return properties.stream().filter( Property::secret ).map( Property::name ).toList();
  }
}
