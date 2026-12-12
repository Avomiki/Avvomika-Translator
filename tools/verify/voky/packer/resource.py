# Reduced copy of voky1/sims4-translator packer/resource.py (MIT). UI/config dependencies removed.
from collections import namedtuple
class Resource(namedtuple('Resource', 'id locator size package')):
    __slots__ = ()
    @property
    def content(self):
        return self.package.content(self)
class ResourceID(namedtuple('ResourceID', 'group instance type')):
    __slots__ = ()
