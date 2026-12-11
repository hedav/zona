# Zona

App Android de running por zonas de color (azul, verde, amarilla y roja), con coach por voz y planes según tu objetivo.

- **Objetivos:** empezar a correr (Couch to 5K), estar en forma, bajar de peso, o correr una carrera (5K, 10K, media maratón, maratón) con tiempo objetivo y fecha.
- **Test de evaluación de 12′** que calibra tus zonas de pulso y de ritmo.
- **Funciona solo con el teléfono** (GPS y contador de pasos). Opcionalmente se conecta por Bluetooth a una banda de pulso (0x180D) y a un podómetro (0x1814).
- **Planes basados en evidencia:** ritmos VDOT (Daniels), ≥80 % suave, progresión prudente, afinamiento de 2 a 3 semanas y fuerza opcional 2×/semana. Fuentes en la pantalla del plan.
- **Exporta** TCX (Strava, Garmin) y JSON. El panel web está en `web/index.html`.

## Compilar

```
./gradlew testDebugUnitTest assembleDebug
```

APK: ver [Releases](../../releases).
