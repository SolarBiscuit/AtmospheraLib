package com.seibel.distanthorizons.api.objects;

/**
 * Compile-only stand-in for Distant Horizons' API type of the same name (checked against DH 3.4.0): only the
 * members AtmospheraLib uses. Never shipped; at run time DH's own class is loaded.
 */
public class DhApiResult<T> {
    public boolean success;
    public String message;
    public T payload;
}
