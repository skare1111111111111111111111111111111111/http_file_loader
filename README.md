# http_file_loader

A simple Java app that downloads files from one or more URLs concurrently.

## Features
 - Load a list of URLs from a .txt file or paste them into the UI
 - Parallel downloading each file with a configurable thread pool
 - Download stats showing(percentage, size)
 - Final summary report (done / cancelled / failed)

## Requirements

- Java 17 or newer (uses `java.net.http.HttpClient`)
- No external dependencies