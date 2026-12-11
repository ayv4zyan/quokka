package app.quokka

/**
 * Marks instrumentation tests whose purpose is generating visual review screenshot galleries
 * rather than asserting behavior not already covered by the functional suites.
 * Skipped in fast CI runs via `-e notAnnotation app.quokka.VisualReview` and included in `--full`.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class VisualReview
