trace window: 5384 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      98.9     1.22     2.67
AndroidOwner:measureAndLayout                           165      57.3     0.35     1.11
animation                                                73      46.1     0.63     1.50
compose:lazy:prefetch:compose                            45      37.8     0.84     1.47
traversal                                                81      29.3     0.36     0.92
draw-VRI[MainActivity]                                   81      28.7     0.35     0.91
Compose:recompose                                        46      28.5     0.62     1.11
compose:lazy:prefetch:execute:urgent                     16      24.7     1.55     2.33
Record View#draw()                                       81      24.5     0.30     0.86
input                                                    81      23.0     0.28     0.50
VRI[MainActivity]                                        81      22.8     0.28     0.50
compose:lazy:prefetch:measure                            45      18.4     0.41     0.75
AndroidOwner:onTouch                                     96      17.7     0.18     0.56
AndroidOwner:draw                                        80      16.7     0.21     0.72

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     460.5     5.69     6.80
Drawing  0.00  0.00 #.00 #.00                            80     454.0     5.67     6.72
eglSwapBuffersWithDamageKHR                              80     421.8     5.27     6.35
egl::Surface::swapWithDamage                             80     421.3     5.27     6.34
WindowSurfaceVk::swapImpl                                80     421.0     5.26     6.34
WindowSurfaceVk::present                                 80     420.8     5.26     6.34
QueuePresentKHR                                          80     416.4     5.21     6.29
flush commands                                           80      19.9     0.25     0.36
~GraphicBuffer                                           80      15.0     0.19     0.35
freeBuffer                                               80      14.9     0.19     0.35
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    160      11.0     0.07     0.15
queueBuffer                                             160       9.0     0.06     0.15
ContextVk::flushAndSubmitCommands                       160       4.7     0.03     0.08
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    160       3.7     0.02     0.07
