export type DateRange={from:string;to:string}
/** A committed new primary range is navigable; all other state stays in the current entry. */
export function rangeHistoryMode(previous:DateRange,next:DateRange):'push'|'replace'{return previous.from===next.from&&previous.to===next.to?'replace':'push'}
