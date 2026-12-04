export type EvolutionNode = { id:string; sha:string; filePath:string; kind:"METHOD"|"CLASS"; signature:string; startLine:number; endLine:number; startColumn:number; endColumn:number };
export type EvolutionLink = { id:string; fromId:string; toId:string; commitSha:string; relation:string; confidence:"CONFIRMED"|"INFERRED"; reason:string; refactoringType:string; description:string; commitMessage:string };
export type EvolutionCoverage = { commits:number; completed:number; failed:number; pending:number; notAnalyzed:number; unindexedRefactorings:number; scope:string };
export type EvolutionGraph = { headSha:string; elements:EvolutionNode[]; nodes:EvolutionNode[]; links:EvolutionLink[]; coverage:EvolutionCoverage; partial:boolean };
