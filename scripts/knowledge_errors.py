"""Shared errors for online and offline KnowledgeAccess clients."""


class KnowledgeError(Exception):
    def __init__(self, data):
        self.data = data
        super().__init__(str(data))
