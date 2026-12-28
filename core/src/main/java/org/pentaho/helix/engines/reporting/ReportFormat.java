/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: Apache-2.0 */

package org.pentaho.helix.engines.reporting;

/**
 * An output format of the Reporting engine (CWBA-875).
 */
public enum ReportFormat {
  /** Paginated PDF. */
  PDF( "application/pdf", "pdf" ),
  /** HTML in pages. */
  HTML_PAGED( "text/html", "html" ),
  /** HTML as one stream, no pages. */
  HTML_STREAM( "text/html", "html" ),
  /** HTML with its images and style sheets, in a zip file. */
  HTML_ZIP( "application/zip", "zip" ),
  /** Excel 97-2003 workbook. */
  XLS( "application/vnd.ms-excel", "xls" ),
  /** Excel workbook. */
  XLSX( "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx" ),
  /** Comma-separated values. */
  CSV( "text/csv", "csv" ),
  /** Rich text. */
  RTF( "application/rtf", "rtf" ),
  /** The report's data and layout as XML. */
  XML( "application/xml", "xml" ),
  /** Plain text. */
  TXT( "text/plain", "txt" ),
  /** One page as an image; needs {@link RenderRequest#page()}. */
  PNG( "image/png", "png" );

  private final String contentType;
  private final String fileExtension;

  ReportFormat( String contentType, String fileExtension ) {
    this.contentType = contentType;
    this.fileExtension = fileExtension;
  }

  /** The media type of the output. */
  public String contentType() {
    return contentType;
  }

  /** The usual file name extension, without the dot. */
  public String fileExtension() {
    return fileExtension;
  }
}
