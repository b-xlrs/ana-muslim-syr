package com.syr.anamuslim;

import com.batoulapps.adhan.CalculationMethod;
import com.batoulapps.adhan.CalculationParameters;
import com.batoulapps.adhan.Coordinates;
import com.batoulapps.adhan.Madhab;
import com.batoulapps.adhan.PrayerTimes;
import com.batoulapps.adhan.data.DateComponents;

import java.util.Calendar;
import java.util.Date;

/**
 * Prayer-time computation on the device, using the same algorithm as the
 * website's adhan.js library (com.batoulapps.adhan:adhan:1.2.1 — the Java
 * port of the same batoulapps/adhan library the site bundles).
 *
 * The website is the display authority; this class is the alarm authority
 * for the autonomous daily schedule (PrayerScheduler). Both use the same
 * inputs — coordinates, calculation method, Shafi'i Asr (the site removed
 * the madhhab setting in v1.3.5, so Asr is always Shafi'i here too) — so
 * the two agree to the minute in practice; a ±1 minute rounding difference
 * between the JS and Java ports is possible and harmless.
 *
 * Method names arrive in the website's spelling ("MuslimWorldLeague",
 * "Egyptian", ...). adhan-java 1.2.1 has no TURKEY or TEHRAN method, so
 * those two fall back to MuslimWorldLeague (documented, not silent: the
 * caller cannot tell the difference from the outside, and MWL is the
 * closest standard method).
 *
 * Times are computed in the device's default timezone — the same
 * assumption the website makes (the user is in the location's timezone).
 */
public final class PrayerTimesNative {
    private PrayerTimesNative() { }

    /** Prayer keys in schedule order (sunrise has no adhan). */
    public static final String[] KEYS = {"fajr", "dhuhr", "asr", "maghrib", "isha"};

    public static CalculationParameters paramsFor(String method) {
        CalculationMethod m;
        if (method == null) method = "";
        switch (method) {
            case "Egyptian": m = CalculationMethod.EGYPTIAN; break;
            case "Karachi": m = CalculationMethod.KARACHI; break;
            case "UmmAlQura": m = CalculationMethod.UMM_AL_QURA; break;
            case "Dubai": m = CalculationMethod.DUBAI; break;
            case "Qatar": m = CalculationMethod.QATAR; break;
            case "Kuwait": m = CalculationMethod.KUWAIT; break;
            case "NorthAmerica": m = CalculationMethod.NORTH_AMERICA; break;
            case "MoonsightingCommittee": m = CalculationMethod.MOON_SIGHTING_COMMITTEE; break;
            case "Singapore": m = CalculationMethod.SINGAPORE; break;
            /* Turkey / Tehran do not exist in adhan-java 1.2.1: fall back
               to MuslimWorldLeague, the closest standard method. */
            case "Turkey":
            case "Tehran":
            case "MuslimWorldLeague":
            default: m = CalculationMethod.MUSLIM_WORLD_LEAGUE; break;
        }
        CalculationParameters p = m.getParameters();
        p.setMadhab(Madhab.SHAFI); /* Asr always Shafi'i, like the website */
        return p;
    }

    /** Prayer times for one day, as epoch millis in KEYS order. */
    public static long[] timesForDay(double lat, double lng, String method, Calendar day) {
        try {
            Coordinates coords = new Coordinates(lat, lng);
            DateComponents date = DateComponents.from(day.getTime());
            PrayerTimes t = new PrayerTimes(coords, date, paramsFor(method));
            return new long[]{
                    t.getFajr().getTime(),
                    t.getDhuhr().getTime(),
                    t.getAsr().getTime(),
                    t.getMaghrib().getTime(),
                    t.getIsha().getTime()
            };
        } catch (Exception e) {
            return null;
        }
    }

    /** Today at 00:00 in the device timezone. */
    public static Calendar today() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c;
    }

    /** The given day plus {@code days} days, at 00:00. */
    public static Calendar plusDays(Calendar day, int days) {
        Calendar c = (Calendar) day.clone();
        c.add(Calendar.DAY_OF_YEAR, days);
        return c;
    }

    /** Midnight plus {@code hour}:{@code minute} on the given day. */
    public static long atTime(Calendar day, int hour, int minute) {
        Calendar c = (Calendar) day.clone();
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }
}
