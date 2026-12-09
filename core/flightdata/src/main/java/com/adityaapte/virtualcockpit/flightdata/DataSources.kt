package com.adityaapte.virtualcockpit.flightdata

/** Ids of inputs that [FlightDataSource.setDisabledSources] can switch off. */
object DataSources {
    const val BARO = "baro"
    const val COMPASS = "compass"
    const val GPS_ATTITUDE = "gps_att"
    const val SENSOR_ATTITUDE = "sensor_att"
    const val AUTO_QNH = "auto_qnh"
}
